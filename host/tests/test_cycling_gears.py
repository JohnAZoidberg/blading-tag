"""A crank sensor must work without a foot tag, including in Android exports."""
import json
import zipfile

import numpy as np
import pytest

from bladetag.cli import main
from bladetag.cycling import analyze
from bladetag.cycling_gears import bike_from_file
from bladetag.session import GPS_COLUMNS, Session, load_session

HEADER = "elapsed_ns,crank_revs,crank_ticks,cadence_rpm\n"
BIKE = dict(name="Test", activity="cycling", chainrings=[50, 34], sprockets=[17, 25, 28],
            wheel_circumference_mm=2000)


def ride(tmp_path, seconds=20):
    gps = np.full(seconds + 1, np.nan, dtype=[(c, 'f8') for c in GPS_COLUMNS])
    gps['elapsed_ns'] = np.arange(seconds + 1)*1e9
    gps['speed_mps'] = 4
    gps['h_acc_m'] = 5
    gps['alt_m'] = np.arange(seconds + 1)
    meta = dict(format_version=1, start_elapsed_ns=0, end_elapsed_ns=seconds*10**9,
                start_utc="2026-12-27T00:00:00Z", activity="cycling", gear="Test", gear_profile=BIKE)
    rows = ''.join(f"{i*10**9},{i},{i*1024},60\n" for i in range(seconds+1))
    return Session(tmp_path, meta, [], gps, cycling_csv=(HEADER + rows).encode())


def test_overlap_and_weighted_timeline(tmp_path):
    result = analyze(ride(tmp_path), focus=["0:00:00-0:00:20=Whole"])
    c = result['crank']
    assert c['pedaling'] == c['turns'] == 20
    assert c['stable'] == c['matched'] == 16  # drop two events at each edge
    assert c['unique'] == 0  # both 34/17 and 50/25
    assert c['events']['candidates'][5] == 2
    assert c['highlights'][0]['distance'] == 80
    assert all(p['cadence'] == 60 and p['ratio'] == 2 for p in result['timeline'])
    assert result['summary']['development_m'] == 4
    assert 'foot IMU' not in str(result['findings'])
    json.dumps(result, allow_nan=False)


def test_wrap_duplicate_missing_rate_gap_and_reset_without_gps(tmp_path):
    s = ride(tmp_path)
    s.gps = None
    s.cycling_csv = (HEADER +
        "0,65535,65024,\n1000000000,0,512,60\n1500000000,0,512,60\n"
        "3000000000,1,2560,30\n4000000000,2,3584,\n5000000000,0,0,\n"
        "6000000000,0,0,0\n70000000000,1,1024,60\n").encode()
    c = analyze(s)['crank']
    assert (c['turns'], c['pedaling'], c['average'], c['median'], c['peak']) == (2, 3, 40, 30, 60)
    assert c['stable'] == c['matched'] == 0
    assert c['events']['speed'] == [None, None]


def test_profile_precedence_and_missing_data(tmp_path):
    s = ride(tmp_path)
    s.meta['gear'] = "Other"  # stale snapshot
    s.meta['cycling'] = dict(wheel_mm=2100)
    assert not analyze(s)['crank']['setup']['pairs']
    s.gps['speed_mps'] = 4 * (34/28) / 2
    c = analyze(s, bike=BIKE, lag_s=1)['crank']
    assert c['setup']['wheel_mm'] == 2000
    assert c['unique'] == 15
    assert c['events']['t'][2] == 1.5
    assert analyze(s, bike=BIKE, wheel_mm=2200)['crank']['matched'] == 0
    s.gps = s.gps[[0, -1]]
    assert analyze(s, bike=BIKE)['crank']['stable'] == 0
    partial = dict(activity="cycling", cassette_range="12-28", chainrings=[34])
    assert not analyze(s, bike=partial)['crank']['setup']['pairs']
    s.cycling_csv = b"elapsed_ns,wheel_revs,speed_kmh\n0,1,22.5\n"
    assert analyze(s)['crank'] is None


def test_profiles_zip_and_cli(tmp_path):
    s = ride(tmp_path)
    path = tmp_path / "ride.zip"
    with zipfile.ZipFile(path, 'w') as z:
        z.writestr('ride/session.json', json.dumps(s.meta))
        z.writestr('ride/cycling.csv', s.cycling_csv)
    assert load_session(path).cycling_csv == s.cycling_csv
    bikes = tmp_path / 'profiles.json'
    bikes.write_text(json.dumps([BIKE, dict(BIKE, name="Second"), dict(activity="skating")]))
    with pytest.raises(ValueError, match="exactly one"):
        bike_from_file(bikes)
    with pytest.raises(ValueError, match="within the recording"):
        analyze(s, focus=['0:00:00-0:01:00=Out of bounds'])
    report = tmp_path / 'ride.html'
    main(['cycling-report', str(path), '--bike-file', str(bikes), '--bike', 'Test',
          '--highlight', '0:00:00-0:00:10=</script><script>bad()', '-o', str(report)])
    text = report.read_text()
    assert 'id="fingerprint"' in text and 'bladetag cycling-report' in text
    assert '</script><script>bad()' not in text and 'https://' not in text
    assert '__CYCLING_DATA__' not in text


def test_climb_shifts_require_stable_unique_adjacent_matches():
    from bladetag.cycling_shifts import _changes

    # Shift to an easier gear, then reverse 15 seconds later.
    k = np.repeat([1, 0, 1], 15)
    pairs = [(34, 28), (34, 25), (34, 23)]
    e = dict(t=np.arange(45), seconds=np.ones(45), candidates=np.ones(45),
             nearest=k, speed=np.full(45, 10.), rpm=np.where(k == 1, 62., 69.))
    grade = np.full(45, 6.)
    changes = _changes(e, pairs, grade)
    assert [c['down'] for c in changes] == [True, False]
    assert changes[1]['reversal']
    assert changes[0]['before'][0] == 62 and changes[0]['after'][0] == 69
    assert not _changes(e, pairs, grade*0)
    assert not _changes(dict(e, nearest=2*k), pairs, grade)
    assert not _changes(dict(e, candidates=np.full(45, 2)), pairs, grade)
    assert not _changes(dict(e, t=np.arange(45)+np.repeat([0, 8, 16], 15)), pairs, grade)
