import json
import threading
from urllib.error import HTTPError
from urllib.request import Request, urlopen
import zipfile

import pytest
from bladetag.web import Library, Handler, ThreadingHTTPServer


def recording(tmp_path):
    path = tmp_path / 'walk.zip'
    with zipfile.ZipFile(path, 'w') as z:
        z.writestr('session.json', json.dumps(dict(format_version=1, activity='cycling',
            start_utc='2026-11-16T00:00:00Z', start_elapsed_ns=0, tags=[])))
    return path


def test_import_render_persist_and_cache(tmp_path):
    library = Library(tmp_path / 'library')
    source = recording(tmp_path)
    identity = library.ingest(source)
    assert library.ingest(source) == identity
    library.pool.shutdown(wait=True)
    job = next(iter(library.state['jobs'].values()))
    assert job['status'] == 'ready', job['error']
    assert library.enqueue('cycling-report', [identity]) == job['id']
    page = library.root / 'reports' / job['id'] / 'index.html'
    assert '<html' in page.read_text().lower()
    reopened = Library(library.root)
    assert reopened.snapshot() == library.snapshot()
    reopened.pool.shutdown()


def test_validation_and_restart(tmp_path):
    library = Library(tmp_path / 'library')
    with pytest.raises(ValueError):
        library.enqueue('oops', ['missing'])
    with pytest.raises(ValueError):
        library.enqueue('cycling-report', ['missing'])
    library.state['jobs']['interrupted'] = dict(status='running')
    library.save()
    reopened = Library(library.root)
    assert reopened.state['jobs']['interrupted']['status'] == 'failed'
    library.pool.shutdown()
    reopened.pool.shutdown()


def test_http_upload_and_origin_guard(tmp_path):
    library = Library(tmp_path / 'library')
    server = ThreadingHTTPServer(('127.0.0.1', 0), Handler)
    server.library = library
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    base = f'http://127.0.0.1:{server.server_port}'
    try:
        page = urlopen(base).read()
        assert b'Recording library' in page and b'href="#map"' in page
        for stem in ('leaflet', 'web_map'):
            for ext, mime in (('js', 'text/javascript'), ('css', 'text/css')):
                path = f'/{stem}.{ext}'
                assert path.encode() in page
                asset = urlopen(base + path)
                assert asset.headers.get_content_type() == mime
                assert asset.read()
        with pytest.raises(HTTPError):
            urlopen(base + '/web.py')
        data = recording(tmp_path).read_bytes()
        request = Request(base + '/api/upload', data=data,
                          headers={'Content-Type': 'application/zip'})
        identity = json.load(urlopen(request))['id']
        assert identity in json.load(urlopen(base + '/api/library'))['datasets']
        route = base + '/api/route/'
        assert json.load(urlopen(route + identity)) == {'seconds': None, 'parts': []}
        with pytest.raises(HTTPError) as exc:
            urlopen(route + 'unknown')
        assert exc.value.code == 404

        # A later import is available immediately, even without an analysis job.
        source = tmp_path / 'nested.zip'
        with zipfile.ZipFile(source, 'w') as z:
            z.writestr('trip/session.json', json.dumps(dict(format_version=1, start_elapsed_ns=0,
                         end_elapsed_ns=60_000_000_000, tags=[], notes='private')))
            z.writestr('trip/gps.csv', 'elapsed_ns,lat,lon,h_acc_m\n0,25,121,3\n1000000000,25.1,121,3\n')
        new_id = library.ingest(source)
        assert json.load(urlopen(route + new_id)) == {
            'seconds': 60, 'parts': [[[25, 121], [25.1, 121]]]}
        assert 'parts' not in json.load(urlopen(base + '/api/library'))['datasets'][new_id]
        library.pool.shutdown(wait=True)
        job = next(iter(library.state['jobs'].values()))
        response = urlopen(base + '/export/' + job['id'])
        assert 'attachment' in response.headers['Content-Disposition']
        assert response.read() == urlopen(base + '/view/' + job['id']).read()
        with pytest.raises(ValueError, match='walking'):
            library.enqueue('walking-report', [identity])
        rebound = Request(base + '/api/library', headers={'Host': 'example.com'})
        with pytest.raises(HTTPError) as exc:
            urlopen(rebound)
        assert exc.value.code == 403
        hostile = Request(base + '/api/render', data=b'{}', headers={
            'Content-Type': 'application/json', 'Origin': 'https://example.com'})
        with pytest.raises(HTTPError) as exc:
            urlopen(hostile)
        assert exc.value.code == 403
        with pytest.raises(HTTPError):
            urlopen(base + '/view/../../library.json')
    finally:
        server.shutdown()
        server.server_close()
        thread.join()
        library.pool.shutdown(wait=True)


def test_skating_3d_renders_and_embeds_offline_dependencies(tmp_path, monkeypatch):
    from importlib import resources
    from types import SimpleNamespace
    from bladetag import web

    library = Library(tmp_path / 'library')
    library.state['datasets']['skate'] = dict(activity='skating')
    calls = []

    def render(command, **kwargs):
        calls.append(command)
        output = command[command.index('-o') + 1]
        template = resources.files('bladetag').joinpath('viz3d_template.html').read_text()
        from pathlib import Path
        Path(output).write_text(template)
        return SimpleNamespace(returncode=0)

    monkeypatch.setattr(web.subprocess, 'run', render)
    identity = library.enqueue('viz3d', ['skate'])
    library.pool.shutdown(wait=True)
    assert library.state['jobs'][identity]['status'] == 'ready'
    assert calls[0][3] == 'viz3d'
    page = (library.root / 'reports' / identity / 'index.html').read_text()
    assert '<script src=' not in page
    assert 'https://fonts.googleapis.com' not in page
    assert 'THREE.OrbitControls' in page
    assert 'Permission is hereby granted' in page
    assert library.enqueue('viz3d', ['skate']) == identity
    with pytest.raises(ValueError, match='cycling'):
        library.enqueue('cycling3d', ['skate'])


def test_ride_map_accepts_several_cycling_recordings(tmp_path):
    library = Library(tmp_path / 'library')
    a = library.ingest(recording(tmp_path))
    other = tmp_path / 'ride2.zip'
    with zipfile.ZipFile(other, 'w') as z:
        z.writestr('session.json', json.dumps(dict(format_version=1, activity='cycling',
            start_utc='2026-11-16T06:00:00Z', start_elapsed_ns=0, tags=[])))
    b = library.ingest(other)
    key = library.enqueue('ride-map', [a, b])
    library.pool.shutdown(wait=True)
    job = library.state['jobs'][key]
    assert job['status'] == 'ready', job['error']
    assert '<html' in (library.root / 'reports' / key / 'index.html').read_text().lower()


def test_map_route_breaks_gaps_and_omits_bad_fixes(tmp_path):
    from bladetag.web import map_route

    (tmp_path / 'session.json').write_text('{}')
    (tmp_path / 'gps.csv').write_text(
        'elapsed_ns,lat,lon,h_acc_m\n'
        '0,25,121,30\n'
        '1000000000,25.1,121.1,2\n'
        '2000000000,25.2,121.2,31\n'
        '3000000000,NaN,121,3\n'
        '4000000000,25,181,3\n'
        '5000000000,25,122,\n'
        '6000000000,95,122,4\n'
        'NaN,26,123,4\n'
        '32000000000,26,122,4\n'
        '62000000000,26.1,122.1,3\n'
        '50000000000,26.2,122.2,3\n'
    )
    assert map_route(tmp_path)['parts'] == [
        [[25, 121], [25.1, 121.1]], [[26, 122], [26.1, 122.1]]]
