"""Conservative shift candidates on climbs, from the existing crank report."""
import numpy as np

from .cycling_gears import _median


def _changes(events, pairs, grade):
    """Look for sustained changes between uniquely matched adjacent rear gears."""
    t, dt, k, n, rpm = (np.asarray(events[key]) for key in ('t', 'seconds', 'nearest', 'candidates', 'rpm'))
    speed = np.asarray(events['speed'], dtype=float)
    unique = np.flatnonzero(n == 1)
    teeth = sorted({rear for _, rear in pairs})
    changes = []
    for a, b in zip(unique, unique[1:]):
        i, j = k[a], k[b]
        if i == j or t[b] - t[a] > 8:
            continue
        front, rear = pairs[i]
        new_front, new_rear = pairs[j]
        if front != new_front or abs(teeth.index(rear) - teeth.index(new_rear)) != 1:
            continue
        at = (t[a] + t[b]) / 2
        lo, mid, hi = np.searchsorted(t, [at - 10, at, at + 10])
        if np.any(np.diff(t[lo:hi]) > 3):
            continue
        sides = []
        for sl, gear in [(slice(lo, mid), i), (slice(mid, hi), j)]:
            good = n[sl] == 1
            same = k[sl] == gear
            if dt[sl][good & same].sum() < 5 or dt[sl][good & ~same].sum() > 1.5:
                break
            values = [_median(y[sl], dt[sl]) for y in (rpm, speed, grade)]
            if None in values or values[-1] < 3:
                break
            sides.append(values)
        if len(sides) != 2:
            continue
        previous = changes[-1] if changes else None
        reversal = previous and at - previous['at'] <= 30 and previous['to'] == i and previous['src'] == j
        changes.append(dict(at=at, src=i, to=j, down=bool(new_rear > rear), before=sides[0],
                            after=sides[1], reversal=bool(reversal)))
    return changes


def uphill(session, crank, timeline):
    # Reuse the ride map's altitude filtering without fetching roads or filling gaps.
    from . import ride_map
    e = crank['events']
    t = np.array(e['t'])
    seconds = np.array([p['t'] for p in timeline]) + ride_map.BIN_S / 2
    distance = np.array([p['distance'] for p in timeline]) * 1000
    alt = ride_map._bin_altitude(session, len(timeline))
    slope = np.full_like(seconds, np.nan)
    for run in ride_map._runs(seconds, distance, alt):
        d = distance[run]
        slope[run] = ride_map.grade_along_distance(d, ride_map.smooth_along_distance(d, alt[run]))
    if not len(seconds):
        return None
    grade = np.interp(t, seconds, slope, left=np.nan, right=np.nan)
    if not np.any(grade >= 3):
        return None
    dt, rpm, k = (np.asarray(e[key]) for key in ('seconds', 'rpm', 'nearest'))
    slow = (grade >= 3) & (rpm < 55)
    changes = _changes(e, crank['setup']['pairs'], grade)
    for change in changes:
        at = change['at']
        g0, g1 = np.interp([at-30, at+30], seconds, slope, left=np.nan, right=np.nan)
        change['grade_delta'] = g1 - g0
    return dict(changes=changes,
                slow=dt[slow].sum(), lowest=dt[slow & (k == 0)].sum(),
                available=dt[slow & (k > 0)].sum(), unknown=dt[slow & (k < 0)].sum())
