"""Find repeated circuits without assuming a track length or a fixed lap time."""
from __future__ import annotations

import numpy as np
from scipy.spatial import cKDTree

MIN_LAP_M = 100
GATE_RADIUS_M = 15


def _shape(xy, distance, start, end):
    """Sample a lap at equal distances, so a change of pace or a rest is OK."""
    d = np.linspace(start, end, 33)[:-1]
    points = np.column_stack([np.interp(d, distance, axis) for axis in xy.T])
    # Require enclosed area. A repeated shuttle can also cross a gate in
    # the same direction, but retraces its path on each return.
    x, y = points.T
    area = abs(x @ np.roll(y, 1) - y @ np.roll(x, 1)) / 2
    if area < .012 * (end - start)**2:
        return None
    return points


def _passes(i, tree, t, distance, xy, direction, norm):
    # Interpolate forward crossings of the line perpendicular to travel.
    j = np.array(sorted(tree.query_ball_point(xy[i], GATE_RADIUS_M + 5)))
    j = j[(j < len(t) - 1) & (norm[j] >= 5) & (direction[j] @ direction[i] > .7)]
    before = (xy[j] - xy[i]) @ direction[i]
    after = (xy[j+1] - xy[i]) @ direction[i]
    crossing = (before <= 1e-6) & (after >= -1e-6) & (after > before)
    j = j[crossing]
    if len(j) < 3:
        return []
    f = np.clip(-before[crossing] / (after - before)[crossing], 0, 1)
    offset = np.linalg.norm(xy[j] + f[:, None] * (xy[j+1] - xy[j]) - xy[i], axis=1)
    times = t[j] + f * (t[j+1] - t[j])
    metres = distance[j] + f * (distance[j+1] - distance[j])
    passes = []
    for time, d, error in zip(times, metres, offset):
        if error > GATE_RADIUS_M or (passes and d - passes[-1][1] < MIN_LAP_M / 2):
            continue
        passes.append((time, d))
    return passes


def _circuit(t, distance, xy, running):
    """Try gates along the route. Keep the longest sequence of matching laps."""
    if distance[-1] - distance[0] < 2 * MIN_LAP_M:
        return []
    # Local direction over about 16 m. Sample candidate gates every 20 m
    # rather than at every fix, especially while standing still.
    left = np.searchsorted(distance, distance - 8)
    right = np.minimum(np.searchsorted(distance, distance + 8), len(t) - 1)
    direction = xy[right] - xy[left]
    norm = np.linalg.norm(direction, axis=1)
    direction /= np.maximum(norm[:, None], 1e-6)
    tree = cKDTree(xy)
    best = []
    # Prefer a gate near the start of cooldown when lap counts tie.
    finishes = np.flatnonzero(running[:-1] & ~running[1:])
    regular = np.searchsorted(distance, np.arange(distance[0], distance[-1], 20))
    for i in np.r_[finishes, regular]:
        if norm[i] < 5:
            continue
        passes = _passes(i, tree, t, distance, xy, direction, norm)
        if len(passes) <= max(2, len(best)):
            continue

        sequence = []
        previous = None
        previous_length = 0.
        for (a, start), (b, end) in zip(passes, passes[1:]):
            length = end - start
            shape = _shape(xy, distance, start, end) if length >= MIN_LAP_M else None
            if shape is None:
                previous = None
                continue
            if (previous is None or abs(length - previous_length) > .12 * previous_length
                    or np.mean(np.linalg.norm(shape - previous, axis=1)) > GATE_RADIUS_M):
                sequence = [a]
            sequence.append(b)
            previous, previous_length = shape, length
            if len(sequence) > max(2, len(best)):
                best = sequence.copy()
    return best


def detect_laps(t, lat, lon, distance, running, max_gap_s):
    """Return groups of crossing times. Invalid positions or speed break the route."""
    valid = np.isfinite(lat) & np.isfinite(lon) & np.isfinite(distance)
    indices = np.flatnonzero(valid)
    groups = []
    breaks = (np.diff(indices) > 1) | (np.diff(t[indices]) > max_gap_s)
    for ix in np.split(indices, np.flatnonzero(breaks) + 1):
        if len(ix) < 3:
            continue
        east = (lon[ix] - lon[ix[0]]) * np.cos(np.deg2rad(lat[ix[0]]))
        north = lat[ix] - lat[ix[0]]
        xy = np.column_stack([east, north]) * 111320
        crossings = _circuit(t[ix], distance[ix], xy, running[ix])
        if crossings:
            groups.append(crossings)
    return groups
