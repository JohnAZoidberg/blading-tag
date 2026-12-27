"""Two monitors share an elapsed clock but never substitute for each other."""
import json
import zipfile

import numpy as np
import pytest

from bladetag import cycling, cycling_sensors
from bladetag.session import Session, load_session


def test_pair_in_zip_and_folder_and_missing_primary(tmp_path):
    meta = dict(format_version=1, activity='cycling', start_utc='2026-12-27T00:00:00Z',
                start_elapsed_ns=0, end_elapsed_ns=10_000_000_000,
                heart_rate=dict(name='Strap', file='heartrate.csv'),
                heart_rate_secondary=dict(name='Watch</script>', file='heartrate-secondary.csv'))
    (tmp_path/'session.json').write_text(json.dumps(meta))
    header = 'elapsed_ns,bpm,contact_supported,contact_detected,energy_kj,rr_ticks,raw_hex\n'
    (tmp_path/'heartrate.csv').write_text(header + '0,100,true,true,,,0664\n')
    (tmp_path/'heartrate-secondary.csv').write_text(header + '0,108,true,true,,,066c\n'
        '2000000000,190,true,false,,,04be\n5000000000,120,true,true,,,0678\n')
    (tmp_path/'cycling-wheel.csv').write_text('elapsed_ns,wheel_revs,speed_kmh\n0,123,20.5\n')
    dest = tmp_path/'session.zip'
    with zipfile.ZipFile(dest, 'w') as archive:
        for f in tmp_path.iterdir():
            if f != dest:
                archive.write(f, 'ride/'+f.name)
    for path in (tmp_path, dest):
        session = load_session(path)
        assert len(session.second_heart_rate) == 3
        output = tmp_path/'page.html'
        ride = cycling.write_report(session, output)
        assert 'Watch</script>' not in output.read_text()
        assert ride['summary']['max_hr_bpm'] == 100
        assert ride['timeline'][0]['wheel'] == 20.5
        assert ride['timeline'][1]['wheel'] is None
        result = ride['hr_comparison']
        assert result['primary']['missing'] == 5
        assert result['second']['missing'] == 3
        assert result['paired_s'] == 2
        assert result['mae'] == result['bias'] == 8
        assert result['within5'] == 0
        assert result['lag_s'] is None
        session.heart_rate = []
        ride = cycling.analyze(session)
        assert ride['summary']['max_hr_bpm'] is None
        assert ride['hr_comparison']['paired_s'] == 0
        assert ride['hr_comparison']['mae'] is None
        assert ride['timeline'][1]['hr_second'] == 120


@pytest.mark.parametrize('lag', [-3, 0, 6])
def test_relative_delay_sign_and_gaps(lag):
    a = np.cumsum(np.random.default_rng(7).normal(0, 2, 600))
    b = np.roll(a, lag) + 5
    b[280:380] = np.nan
    assert cycling_sensors._lag(a, b) == lag
    assert cycling_sensors._lag(a, np.ones_like(a)) is None


def test_no_fallback_or_phantom_sensor_on_legacy_ride(tmp_path):
    s = Session(tmp_path, dict(start_elapsed_ns=0, end_elapsed_ns=10**10, start_utc='2026-01-01T00:00:00Z'), [], None)
    assert cycling.analyze(s)['hr_comparison'] is None
    s.meta['heart_rate_secondary'] = dict(name='Offline')
    assert cycling.analyze(s)['hr_comparison']['second']['missing'] == 10


def test_cadence_screen_requires_sustained_disagreement():
    timeline = [dict(t=t, hr=138, hr_second=161, cadence=80) for t in range(0, 30, 5)]
    assert cycling_sensors._cadence_matches(timeline, [True]*6) == [
        dict(side='Second', factor=2, start=0, seconds=30)]
    assert cycling_sensors._cadence_matches(timeline, [True]*5 + [False]) == []
    timeline[2]['hr'] = 159
    assert cycling_sensors._cadence_matches(timeline, [True]*6) == []
    timeline[2]['hr'] = None
    assert cycling_sensors._cadence_matches(timeline, [True]*6) == []
