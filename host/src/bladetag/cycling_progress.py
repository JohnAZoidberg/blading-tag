"""Offline comparisons of recorded climbs, matched on GPS grade and speed."""
from collections import defaultdict
from html import escape
from importlib import resources
from pathlib import Path
from statistics import mean, median

from . import cycling, ride_map
from .cycling_shifts import uphill
from .report import session_paths
from .session import load_session


def conditions(timeline, grades):
    """Require one minute of fully paired bins per condition per recording."""
    groups = defaultdict(list)
    for row, grade in zip(timeline, grades, strict=True):
        if grade is None or grade < 3 or not row['paired']:
            continue
        key = (3 + 2 * int((grade - 3) // 2), 2 * int(row['speed'] // 2))
        groups[key].append(row['hr'])
    return {key: (mean(values), len(values) * ride_map.BIN_S) for key, values in groups.items()
            if len(values) * ride_map.BIN_S >= 60}


def summarize(session):
    base = cycling.analyze(session)
    tl = base['timeline']
    terrain, _, points, climbs, _ = ride_map.timeline_terrain(session, tl)
    main = max(climbs, key=lambda c: c['gain_m'], default=None)
    slow = change = None
    if base['crank']:
        # Use the same timed events as the individual report, even without gear sizes.
        effort = uphill(session, base['crank'], tl)
        if effort:
            slow = effort['slow'] / 60
        if main:
            section = tl[main['start_i']:main['end_i']+1]
            n = len(section) // 3
            if n:
                early, late = ([p['cadence'] for p in part if p['cadence'] is not None]
                               for part in (section[:n], section[-n:]))
                if min(len(early), len(late)) >= 12:
                    change = median(late) - median(early)
    return dict(start=session.start_utc, gear=session.gear, review=cycling.review_html(session),
                sensor=(session.meta.get('heart_rate') or {}).get('name') or 'Sensor unknown',
                km=base['summary']['distance_km'] if base['summary']['gps_coverage'] else None,
                gain=terrain['climb_m'] if terrain['alt_coverage'] else None,
                main=main, slow=slow, change=change, bands=conditions(tl, points['grade']))


def shared(rides):
    groups = defaultdict(list)
    for ride in rides:
        for key, (hr, seconds) in ride['bands'].items():
            groups[key].append((ride, hr, seconds))
    return {key: rows for key, rows in sorted(groups.items())
            if len({r['start'].astimezone().date() for r, _, _ in rows}) >= 2}


def label(ride):
    return ride['start'].astimezone().strftime('%d %b %Y · %H:%M') + ' · ' + escape(ride['gear'] or 'Unlabelled bike')


def render(rides):
    def fmt(v, spec):
        return '—' if v is None else format(v, spec)

    groups = shared(rides)
    matches, log = [], []
    for (grade, speed), rows in groups.items():
        matches.append(f'<article><h3>{grade}–{grade+2}% <span>at {speed}–{speed+2} km/h</span></h3>')
        for ride, hr, seconds in rows:
            matches.append(f'<div class="match"><span>{label(ride)}<small>{escape(ride["sensor"])}</small></span><b>{hr:.0f} bpm</b>'
                           f'<span>{seconds/60:.1f} min</span></div>')
        matches.append('</article>')
    for ride in rides:
        main = ride['main'] or {}
        metrics = [('Ride km', ride['km'], '.1f'), ('Ascent m', ride['gain'], '.0f'),
                   ('Biggest climb m', main.get('gain_m'), '.0f'), ('Grade %', main.get('grade_pct'), '.1f'),
                   ('Vertical m/h', main.get('vam_m_h'), '.0f'), ('Cadence Δ rpm', ride['change'], '+.1f'),
                   ('Low cadence min', ride['slow'], '.1f')]
        cells = ''.join(f'<td data-label="{name}">{fmt(value, spec)}</td>' for name, value, spec in metrics)
        log.append(f'<tr><th scope="row">{label(ride)}</th>{cells}</tr>')
        if ride['review']:
            log.append(f"""<tr><td colspan="8">{ride['review']}</td></tr>""")
    sensors = {ride['sensor'] for rows in groups.values() for ride, _, _ in rows}
    warning = ('<aside>Heart-rate sensor names differ across these recordings. Compare rides with the same '
               'sensor before drawing conclusions about fitness.</aside>' if len(sensors) > 1 else '')
    template = resources.files('bladetag').joinpath('cycling_progress.html').read_text()
    return template.format(rides=len(rides), bands=len(groups), warning=warning, log=''.join(log),
                           matches=''.join(matches) or '<p>No bands have enough data on two different days yet.</p>')


def write_report(paths, output):
    expanded, _ = session_paths(paths)
    rides = {}
    for path in dict.fromkeys(expanded):
        session = load_session(path)
        if session.activity == 'cycling' and not session.simulated and session.start_utc not in rides:
            rides[session.start_utc] = summarize(session)
    if not rides:
        raise ValueError('No real cycling recordings found')
    ordered = [rides[t] for t in sorted(rides, reverse=True)]
    Path(output).write_text(render(ordered))
    return ordered
