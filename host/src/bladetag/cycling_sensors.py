"""Compare independent BLE streams on the phone's elapsed-time clock."""
import csv
import io

import numpy as np

HOLD_S = 5.


def hold_samples(t, stamps, values):
    """The latest invalid notification must immediately cancel the previous value."""
    grid = np.full(len(t), np.nan)
    if len(stamps):
        order = np.argsort(stamps, kind='stable')
        stamps = stamps[order]
        i = np.searchsorted(stamps, t, side='right') - 1
        valid = (i >= 0) & (t - stamps[i] < HOLD_S)
        grid[valid] = values[order[i[valid]]]
    return grid


def heart_grid(t, rows, origin):
    stamps = np.array([(r['elapsed_ns'] - origin) / 1e9 for r in rows])
    values = np.array([r.get('bpm') or np.nan for r in rows], float)
    contact = np.array([r.get('contact_detected') is not False for r in rows], bool)
    values[~contact | (values < 25) | (values > 240)] = np.nan
    return hold_samples(t, stamps, values)


def wheel_samples(session):
    raw = session.wheel_csv if session.wheel_csv is not None else session.cycling_csv
    stamps, values = [], []
    if raw:
        for row in csv.DictReader(io.StringIO(raw.decode())):
            if not row.get('wheel_revs'):
                continue
            try:
                stamp = (int(row['elapsed_ns']) - session.start_elapsed_ns) / 1e9
                speed = float(row.get('speed_kmh') or np.nan)
            except (TypeError, KeyError, ValueError):
                continue
            stamps.append(stamp)
            values.append(speed if 0 <= speed <= 144 else np.nan)
    return np.array(stamps), np.array(values)


def _lag(primary, second):
    """Align ten-second changes rather than correlating long plateaus."""
    def changes(x):
        spans = np.lib.stride_tricks.sliding_window_view(x, 11)
        return np.where(np.isfinite(spans).all(axis=1), spans[:, -1] - spans[:, 0], np.nan)

    if len(primary) < 130:
        return None
    a, b = changes(primary), changes(second)
    scores = {}
    for lag in range(-15, 16):
        x = a[max(0, -lag):len(a) - max(0, lag)]
        y = b[max(0, lag):len(b) - max(0, -lag)]
        good = np.isfinite(x) & np.isfinite(y)
        if good.sum() < 120:
            continue
        x, y = x[good], y[good]
        if min(x.std(), y.std()) < 2:
            continue
        scores[lag] = np.corrcoef(x, y)[0, 1]
    if not scores:
        return None
    best = max(scores, key=scores.get)
    if abs(best) == 15 or scores[best] < .6:
        return None
    # Suppress ambiguous alignments, including repetitive efforts with several peaks.
    alternatives = [r for lag, r in scores.items() if abs(lag - best) >= 3]
    if not alternatives or scores[best] - max(alternatives) < .02:
        return None
    return best


def _cadence_matches(timeline, paired):
    """Flag sustained coincidence with crank or twice crank frequency, for inspection."""
    matches = []
    for side, other in [('hr', 'hr_second'), ('hr_second', 'hr')]:
        for factor in (1, 2):
            mask = []
            for p, complete in zip(timeline, paired, strict=True):
                a, b, rpm = p[side], p[other], p['cadence']
                mask.append(complete and None not in (a, b, rpm) and abs(a-b) >= 10 and abs(a-factor*rpm) <= 3)
            edges = np.diff(np.r_[False, mask, False].astype(int))
            for i, j in zip(np.flatnonzero(edges == 1), np.flatnonzero(edges == -1)):
                if j-i >= 6:
                    matches.append(dict(side='Primary' if side == 'hr' else 'Second', factor=factor,
                                        start=timeline[i]['t'], seconds=(j-i)*5))
    return sorted(matches, key=lambda m: m['start'])


def compare(session, primary, second, dt, timeline, with_crank):
    both = np.isfinite(primary) & np.isfinite(second)
    seconds = dt[both].sum()
    def sensor(key, grid):
        valid = np.isfinite(grid)
        name = (session.meta.get(key) or {}).get('name') or 'Unnamed HRM'
        return dict(name=name, seconds=dt[valid].sum(), missing=dt[~valid].sum())

    complete = [dt[i:i+5][both[i:i+5]].sum() == 5 for i in range(0, len(dt), 5)]
    result = dict(primary=sensor('heart_rate', primary), second=sensor('heart_rate_secondary', second),
                  paired_s=seconds, lag_s=_lag(primary, second), bias=None, mae=None, within5=None,
                  cadence_matches=_cadence_matches(timeline, complete) if with_crank else None)
    if seconds:
        delta = second[both] - primary[both]
        result.update(bias=np.average(delta, weights=dt[both]), mae=np.average(abs(delta), weights=dt[both]),
                      within5=np.average(abs(delta) <= 5, weights=dt[both]))
    return result
