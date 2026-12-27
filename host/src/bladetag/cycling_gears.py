"""Crank events, cadence and conservative GPS-based gear matching for cycling reports."""
from __future__ import annotations

import csv
import io
import json
from pathlib import Path

import numpy as np

from .session import Session

TOLERANCE = .03


def bike_from_file(path, name=None):
    """Explicit overrides for rides recorded before equipment snapshots."""
    if not path:
        if name:
            raise ValueError("--bike requires --bike-file")
        return None
    try:
        profiles = json.loads(Path(path).read_text())
    except OSError as e:
        raise ValueError(f"Cannot load bike file: {e}") from e
    if isinstance(profiles, dict):
        profiles = [profiles]
    if not isinstance(profiles, list):
        raise ValueError("Expected a bike profile or a list of equipment profiles")
    choices = [p for p in profiles if isinstance(p, dict) and p.get("activity") == "cycling"
               and (not name or p.get("name") == name)]
    if len(choices) != 1:
        raise ValueError("Select exactly one cycling profile with --bike-file FILE --bike NAME")
    return choices[0]


def _setup(session, bike, wheel_mm):
    source = "Profile file"
    if bike is None:
        source = "Session snapshot"
        bike = session.meta.get("gear_profile") or {}
        if (not isinstance(bike, dict) or session.activity != 'cycling'
                or bike.get('activity') != 'cycling' or bike.get('name') != session.gear):
            bike = {}
            source = "Session label"
    calibration = "Command line"
    if wheel_mm is None:
        wheel_mm = bike.get("wheel_circumference_mm")
        calibration = "Bike profile"
    if wheel_mm is None:
        wheel_mm = (session.meta.get("cycling") or {}).get("wheel_mm")
        calibration = "Recorder setting"
    if wheel_mm is not None and (not isinstance(wheel_mm, (float, int)) or not 100 <= wheel_mm <= 5000):
        raise ValueError("Wheel circumference must be 100–5000 mm")
    front, rear = bike.get('chainrings', []), bike.get('sprockets', [])
    for counts in (front, rear):
        if not isinstance(counts, list) or not all(type(n) is int and n > 0 for n in counts) or len(set(counts)) != len(counts):
            raise ValueError("Expected a list of distinct positive tooth counts")
    if rear and bike.get('rear_speeds', len(rear)) != len(rear):
        raise ValueError("Rear speed count does not match sprocket list")
    # Keep identical ratios as separate candidates: e.g. 50/25 and 34/17.
    pairs = sorted(((f, r) for f in front for r in rear), key=lambda p: p[0]/p[1])
    return dict(name=bike.get("name") or session.gear, source=source, wheel_mm=wheel_mm,
                calibration=calibration, tire=bike.get("tire_size"), cassette=bike.get("cassette_model"),
                front=front, rear=rear, pairs=pairs if wheel_mm else [])


def _intervals(session):
    """Return receipt time, timed turns and duration once per changed CSC event."""
    previous = None
    for row in csv.DictReader(io.StringIO(session.cycling_csv.decode())):
        try:
            t = (int(row['elapsed_ns']) - session.start_elapsed_ns) / 1e9
            count, ticks = int(row['crank_revs']), int(row['crank_ticks'])
        except (TypeError, KeyError, ValueError):
            continue
        old = previous
        if old and (t < old[0] or old[1:] == (count, ticks)):
            continue
        previous = t, count, ticks
        if old is None or t - old[0] >= 64:
            continue
        # The sensor clock and revolution count are both unsigned 16-bit values.
        turns = (count - old[1]) % 65536
        seconds = ((ticks - old[2]) % 65536) / 1024
        try:
            recorded = float(row['cadence_rpm'])
        except (TypeError, KeyError, ValueError):
            continue
        if seconds > 0 and 0 < turns * 60 / seconds <= 250 and np.isfinite(recorded) and recorded > 0:
            yield t, turns, seconds


def _median(values, weights):
    indices = np.flatnonzero(np.isfinite(values))
    if not len(indices):
        return None
    indices = indices[np.argsort(values[indices])]
    cum = weights[indices].cumsum()
    return float(values[indices[np.searchsorted(cum, cum[-1] / 2)]])


def _sample(at, times, values, gap):
    if len(times) < 2:
        return np.full_like(at, np.nan)
    i = np.clip(np.searchsorted(times, at), 1, len(times)-1)
    sampled = np.interp(at, times, values, left=np.nan, right=np.nan)
    return np.where(times[i] - times[i-1] <= gap, sampled, np.nan)


def _windows(values):
    return np.lib.stride_tricks.sliding_window_view(np.pad(values, 2, constant_values=np.nan), 5)


def _classify(ratio, stable, ratios):
    """Index of nearest candidate, and count of *all* plausible combinations."""
    best = np.full(len(ratio), np.inf)
    nearest = np.full(len(ratio), -1)
    candidates = np.zeros(len(ratio), int)
    for i, gear in enumerate(ratios):
        error = abs(ratio / gear - 1)
        ok = stable & (error <= TOLERANCE)
        nearest[ok & (error < best)] = i
        best = np.minimum(best, error)
        candidates += ok
    return nearest, candidates


def crank_analysis(session: Session, bike=None, wheel_mm=None, lag_s=0.):
    """Use the sensor clock for pedaling time, the phone clock for GPS alignment."""
    if not np.isfinite(lag_s) or abs(lag_s) > 10:
        raise ValueError("Crank lag must be within ±10 seconds")
    intervals = list(_intervals(session)) if session.cycling_csv else []
    if not intervals:
        return None
    setup = _setup(session, bike, wheel_mm)
    t, turns, dt = np.array(intervals).T
    rpm = 60 * turns / dt
    mid = t - dt/2 - lag_s
    speed = np.full_like(t, np.nan)
    gps = session.gps
    if gps is not None and len(gps):
        gps = gps[np.argsort(gps["elapsed_ns"])]
        gt = (gps['elapsed_ns'] - session.start_elapsed_ns) / 1e9
        v = gps['speed_mps']
        speed = 3.6 * _sample(mid, gt, np.where((v >= 0) & (v <= 40), v, np.nan), 3)
    hr = sorted(session.heart_rate, key=lambda r: r['elapsed_ns'])
    heart = _sample(mid, np.array([(r['elapsed_ns']-session.start_elapsed_ns)/1e9 for r in hr]),
                    np.array([r['bpm'] if r.get('contact_detected') is not False and
                              25 <= (r.get('bpm') or 0) <= 240 else np.nan for r in hr]), 5)
    development = speed / 3.6 * dt / turns
    rollout = (setup["wheel_mm"] or np.nan) / 1000
    windows = _windows(development / rollout)
    ratio = np.median(windows, axis=1)
    close = abs(windows - ratio[:, None]) < .05 * ratio[:, None]
    continuous = np.all(abs(np.diff(_windows(t), axis=1) - _windows(dt)[:, 1:]) < 1, axis=1)
    stable = continuous & (close.sum(axis=1) >= 4) & close[:, 2] & (speed > 4)
    ratios = [f/r for f, r in setup["pairs"]]
    nearest, count = _classify(ratio, stable, ratios)
    sensitivity = []
    if ratios:
        for factor in (.99, 1., 1.01):
            closest, n = _classify(ratio/factor, stable, ratios)
            sensitivity.append(dict(mm=rollout*1000*factor, matched=dt[n > 0].sum(),
                                    lowest=dt[(n == 1) & (closest == 0)].sum()))
    # Index timeline bins by midpoint. Receipt timestamps can arrive in bursts.
    order = np.argsort(mid)
    bins = {}
    for i in order:
        bins.setdefault(int(mid[i]//5)*5, []).append(i)
    track = {}
    for start, idx in bins.items():
        track[start] = dict(cadence=_median(rpm[idx], dt[idx]), development=_median(development[idx], dt[idx]),
                            ratio=_median(np.where(stable[idx], ratio[idx], np.nan), dt[idx]))
    # Compact named columns for the offline inspector and CSV export.
    cols = dict(t=mid, seconds=dt, turns=turns, rpm=rpm, speed=speed, hr=heart, ratio=ratio,
                stable=stable.astype(int), nearest=nearest, candidates=count)
    return dict(setup=setup, lag=lag_s, tolerance=TOLERANCE, pedaling=dt.sum(), turns=turns.sum(),
                average=60*turns.sum()/dt.sum(), median=_median(rpm, dt), peak=rpm.max(),
                peak_time=mid[rpm.argmax()], development=_median(development, dt), stable=dt[stable].sum(),
                matched=dt[count > 0].sum(), unique=dt[count == 1].sum(), sensitivity=sensitivity,
                track=track, end=t.max(), events={k: a[order].round(7).tolist() for k, a in cols.items()})


def highlights(specs, duration, gt, gps):
    """Optional elapsed-time chapters, with GPS distance and endpoint elevation change."""
    def clock(text):
        h, m, s = map(int, text.split(':'))
        if h < 0 or not (0 <= m < 60 and 0 <= s < 60):
            raise ValueError
        return h*3600 + m*60 + s

    result = []
    for spec in specs:
        try:
            interval, label = spec.split('=', 1)
            a, b = map(clock, interval.split('-'))
            if not (a < b <= duration and label.strip()):
                raise ValueError
        except ValueError:
            raise ValueError(f"Expected H:MM:SS-H:MM:SS=Label within the recording, got {spec!r}") from None
        elevation = distance = None
        if gps is not None and len(gps):
            def altitude(t):
                values = gps['alt_m'][abs(gt-t) <= 5]
                return np.nanmedian(values) if np.isfinite(values).any() else np.nan
            elevation = altitude(b) - altitude(a)
            samples = _sample(np.arange(a, b)+.5, gt, gps['speed_mps'], 3)
            if np.all((samples >= 0) & (samples <= 40)):
                distance = samples.sum()
        result.append(dict(start=a, end=b, label=label, elevation=elevation, distance=distance))
    return result
