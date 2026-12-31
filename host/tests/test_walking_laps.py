import json

import numpy as np
import pytest

from bladetag.session import GPS_COLUMNS, Session
from bladetag.walking_context import analyze_session


def track(path, speeds, *, circumference=240, direction=1):
    """One fix per second with a final position at the end of the last interval."""
    distance = np.r_[0, np.cumsum(speeds)]
    radius = circumference / (2 * np.pi)
    angle = direction * distance / radius
    gps = np.full(len(distance), np.nan, dtype=[(c, 'f8') for c in GPS_COLUMNS])
    gps['elapsed_ns'] = np.arange(len(distance)) * 1e9
    gps['lat'] = 25 + radius * np.sin(angle) / 111320
    gps['lon'] = 121 + radius * np.cos(angle) / (111320 * np.cos(np.deg2rad(25)))
    gps['h_acc_m'] = 4
    gps['speed_mps'] = np.r_[speeds, 0]
    return Session(path, dict(start_elapsed_ns=0, end_elapsed_ns=len(distance)*10**9), [], gps)


@pytest.mark.parametrize('direction', [-1, 1])
def test_run_then_walk_one_recording(tmp_path, direction):
    session = track(tmp_path, [3]*160 + [1.5]*160, direction=direction)
    session.heart_rate = [dict(elapsed_ns=i * 10**9, bpm=150 if i < 160 else 110)
                          for i in range(80, 320)]
    result = analyze_session(session)
    json.dumps(result, allow_nan=False)
    run, walk = result['movement']['running'], result['movement']['walking']
    assert run['distance_m'] == 480
    assert walk['distance_m'] == 240
    assert run['duration_s'] == walk['duration_s'] == 160
    assert run['pace_s_km'] == pytest.approx(1000 / 3)
    assert walk['mean_hr_bpm'] == 110
    assert run['hr_s'] == 80
    laps = result['laps']
    assert [lap['duration_s'] for lap in laps] == pytest.approx([80, 80, 160])
    assert [lap['distance_m'] for lap in laps] == pytest.approx([240]*3)
    assert [lap['mean_hr_bpm'] for lap in laps] == [None, 150, 110]
    assert sum(lap['distance_m'] for lap in laps) == pytest.approx(result['summary']['distance_km'] * 1000)


def test_pause_and_partial_loop(tmp_path):
    session = track(tmp_path, [1.5]*75 + [0]*40 + [1.5]*295)
    result = analyze_session(session)
    assert len(result['laps']) == 2
    assert result['laps'][0]['duration_s'] == pytest.approx(200)
    assert result['laps'][0]['walking_s'] == pytest.approx(160)
    assert result['laps'][0]['pace_s_km'] == pytest.approx(200 / .24)
    assert result['movement']['walking']['distance_m'] == 555
    assert result['movement']['low_speed']['duration_s'] == 41


def test_speed_dips_bursts_and_missing_gps(tmp_path):
    session = track(tmp_path, [1]*10 + [3]*2 + [1]*20 + [3]*20 + [1]*3 + [3]*25 + [0]*2 + [1]*5)
    session.gps['speed_acc_mps'][12:20] = 5
    result = analyze_session(session)
    m = result['movement']
    assert m['running']['duration_s'] == 48
    assert m['walking']['duration_s'] == 29
    assert m['running']['distance_m'] == 138
    assert result['summary']['gps_unknown_s'] == 8
    assert sum(r['distance_m'] for r in m.values()) == pytest.approx(result['summary']['distance_km'] * 1000)


def test_breaks_at_gaps_and_bad_fixes(tmp_path):
    session = track(tmp_path, [3]*240)
    for field in ('lat', 'h_acc_m', 'speed_mps'):
        gps = session.gps.copy()
        gps[field][120] = np.nan
        broken = Session(tmp_path, session.meta, [], gps)
        assert not analyze_session(broken)['laps']
    session.gps = np.delete(session.gps, np.arange(115, 125))
    assert not analyze_session(session)['laps']


def test_no_laps_for_single_loop_shuttles_or_stationary_drift(tmp_path):
    assert not analyze_session(track(tmp_path, [2.5]*96))['laps']
    session = track(tmp_path, [2.5]*480)
    session.gps['lat'] = 25
    assert not analyze_session(session)['laps']
    session.gps['speed_mps'] = 0
    assert not analyze_session(session)['laps']


def test_repeatable_laps_with_gps_noise_and_partial_ends(tmp_path):
    session = track(tmp_path, [2.5]*645, circumference=465)
    rng = np.random.default_rng(4)
    for coord in ('lat', 'lon'):
        session.gps[coord] += rng.normal(0, 1.5 / 111320, size=len(session.gps))
    laps = analyze_session(session)['laps']
    assert len(laps) == 3
    assert [r['distance_m'] for r in laps] == pytest.approx([465]*3, abs=8)
