import json
from datetime import datetime, timedelta, timezone

from bladetag import cycling, cycling_progress as progress
from bladetag.session import Session


def test_speed_grade_and_minimum_coverage():
    row = dict(speed=8.0, paired=True, hr=140)
    tl = [row] * 11 + [dict(row, hr=152), dict(row, paired=False), dict(row, speed=10), row, row]
    grades = [7.0] * 12 + [7, 7, None, 9]
    assert progress.conditions(tl, grades) == {(7, 8): (141, 60)}
    tl[0] = dict(row, paired=False)
    assert progress.conditions(tl, grades) == {}


def test_require_separate_days():
    t = datetime(2026, 12, 27, 12, tzinfo=timezone.utc).astimezone().replace(hour=12)
    rides = [dict(start=t+timedelta(hours=h), bands={(5, 10): (140, 70)}) for h in (0, 1, 24)]
    assert not progress.shared(rides[:2])
    assert len(progress.shared(rides)[5, 10]) == 3


def test_review_precedence_escaping_and_no_sensors(tmp_path):
    meta = dict(format_version=1, start_utc='2026-12-27T00:00:00Z', activity='cycling',
                start_elapsed_ns=0, end_elapsed_ns=9_000_000_000, gear='<bike>')
    session = Session(tmp_path, meta, [], None)
    (tmp_path/'ride-review.json').write_text('{"food_before":"local"}')
    assert 'local' in cycling.review_html(session)
    meta['ride_review'] = dict(food_before='<script>', fluid_ml=0, morning_recovery=8)
    (tmp_path/'session.json').write_text(json.dumps(meta))
    output = tmp_path/'report.html'
    for build in (lambda: cycling.write_report(session, output),
                  lambda: progress.write_report([tmp_path], output)):
        build()
        page = output.read_text()
        assert '&lt;script&gt;' in page and '0 mL' in page and '8/10' in page
        assert '· local notes' not in page
    assert 'No bands' in page and '&lt;bike&gt;' in page
    ride = progress.summarize(session)
    assert all(ride[k] is None for k in ('main', 'gain', 'km', 'slow', 'change'))


def test_measured_climb_and_sensor_warning(tmp_path):
    import numpy as np
    from bladetag.session import GPS_COLUMNS

    sec = np.arange(300)
    gps = np.full(len(sec), np.nan, dtype=[(c, 'f8') for c in GPS_COLUMNS])
    gps['elapsed_ns'], gps['lat'], gps['lon'], gps['h_acc_m'] = sec * 1e9, 25, 121, 4
    gps['speed_mps'], gps['alt_m'] = 3, sec * 3 * .06
    meta = dict(start_utc='2026-12-27T00:00:00Z', start_elapsed_ns=0, end_elapsed_ns=300_000_000_000,
                activity='cycling', heart_rate=dict(name='One'))
    session = Session(tmp_path, meta, [], gps, heart_rate=[dict(elapsed_ns=t, bpm=145) for t in gps['elapsed_ns']])
    ride = progress.summarize(session)
    assert ride['main']['gain_m'] > 40
    hr, seconds = ride['bands'][5, 10]
    assert hr == 145 and 200 <= seconds <= 300
    assert ride['slow'] is None
    earlier = dict(ride, start=ride['start']-timedelta(days=2), sensor='Two')
    page = progress.render([ride, earlier])
    assert 'sensor names differ' in page and '145 bpm' in page
