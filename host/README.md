# host

Python tools that run on a laptop: a BLE recorder with a live plot, and the
session analysis. Phases 4 and 6 in [../PLAN.md](../PLAN.md). They implement
both interfaces in [../PROTOCOL.md](../PROTOCOL.md).

> **Status:** the recorder works with a real tag: every rate from 25 to
> 800 Hz with no gaps, and joining a recording after the recorder crashed.
> Link drops lose no samples: the hardware tests (`tests/hw/`) drop the link
> 20 times with `bluetoothctl disconnect` and 8 times with real supervision
> timeouts. Walking out of range hasn't been tried since then. The analysis
> runs on real recordings, but its thresholds still need a real skate session.

## Install

```sh
cd host
uv venv && uv pip install -e '.[all]'      # or: python -m venv .venv && pip install -e '.[all]'
source .venv/bin/activate
```

`[all]` adds bleak (BLE) and matplotlib (plots). Analysis alone only needs
numpy, scipy and pandas. Use `.[dev]` to also get pytest.

## Local activity map

From the repository root, run `host/.venv/bin/python -m bladetag.web --import sessions`
and open the [Map tab](http://127.0.0.1:8765/#map) to view all imported routes
or filter by activity. See [the library guide](WEB.md#activity-map) for details.

## Recording

```sh
bladetag scan                     # tags in range: state, position, battery
bladetag info [ADDR]              # Info + Status
bladetag position [ADDR] left_foot  # where it's worn: left_foot, right_wrist, backpack, …
bladetag record [ADDR] --plot     # record into ./sessions/session-YYYYMMDD-HHMMSS/
bladetag record [ADDR] -a walking -g "Brooks Ghost 15"   # with the activity and the gear (shoes, skates, bike)
bladetag identify [ADDR] 5        # blink the LED
bladetag stop [ADDR]              # stop a recording left running
bladetag sleep [ADDR]             # System OFF
```

`ADDR` can be left out when exactly one tag is in range. `record` stops on
Ctrl-C, after `--duration` seconds, or when the plot window is closed. It
sends STOP and waits for the tag to flush its buffer. If the link drops, it
reconnects and continues the same session without sending START again. If the
tag is already recording when it connects, it joins that session. If the tag
stops on its own (button press, or 5 min without a link), the recording ends
there.

Use `fake` as the address to record from a simulated tag in-process, without
any hardware: `bladetag record fake --plot`.

On Linux (BlueZ) the MTU exchange happens on connect. The recorder warns if
the MTU is below 64, because the tag then refuses START.

BlueZ keeps a link up after the program using it dies. The tag then thinks
it's connected: it stops advertising and its data goes nowhere. When the
recorder can't find a tag by scanning but BlueZ still holds a link to it, it
disconnects that link, so the tag buffers and advertises again (this also
takes the tag from any other program on the laptop that's using it). Stop the
recorder with Ctrl-C (SIGINT), not `kill`, so it can send STOP and save.

## Exploring a recording

Before the analysis can be trusted, look at what a real recording actually
contains:

```sh
bladetag explore SESSION                       # summary + zoomable overview window
bladetag explore SESSION --start 300 --end 900 # only part of the session
bladetag explore SESSION --psd 0:5:standing --psd 120:180:walking --psd 400:460:skating
bladetag explore SESSION --html overview.html   # same overview as a page for any browser
bladetag explore SESSION --png overview.png --export samples.csv
bladetag explore SESSION --strides strides.csv # walking: length of every stride
```

It prints a summary: rest periods and which sensor axis points up during
each one, peaks and clipping against the configured range, vibration RMS
above 20 Hz while moving vs. still, the dominant repetition period, and GPS
speed and accuracy.

The overview window shows on one shared time axis: the accel and gyro axes
(a min/max envelope zoomed out, raw samples once you zoom in), an
acceleration spectrogram, a cadence track (autocorrelation of the gyro in
8 s windows, coloured by how repetitive it is), and GPS speed. Rest periods
are shaded grey and gaps red. `--psd` compares the spectra of time ranges,
e.g. walking vs. skating, smooth vs. rough road, frame vs. cuff mount.

`--html` writes the same overview as one self-contained page (samples
embedded, no network or matplotlib needed; about 4 MB for 20 minutes), so it
can be opened on a phone or sent to someone. Scroll to zoom, drag to pan,
shift-drag to zoom to a range, double-click for the whole session; the
legend buttons hide axes, hovering reads out the values, and the URL keeps
the zoomed range (`overview.html#t=230-360`).

### Walking in 3D

```sh
bladetag walking3d SESSION -o walking3d.html
bladetag walking3d SESSION --tag right_foot --title "Evening walk"
```

Open the generated page locally; it works offline. Drag to orbit, use the
side/top views, scrub through a stride, select a stride on the cadence timeline,
or compare typical early and late strides. The default walking sequence plays
each uninterrupted bout continuously, with the camera following the measured
foot and a trail showing the last few strides. Faded shoes mark foot plants. The ground grid and origin remain fixed in
world coordinates as the camera follows the foot.
All accepted strides are retained; playback resets only when a bout is
interrupted or the recording ends. The lane assumes straight travel; route
curvature is unknown. The selected foot must be labelled `left_foot` or
`right_foot`; the first labelled foot is used by default.

Paths use the same zero-velocity updates at foot plants as walking analysis,
with measured scale and an open path from one plant to the next. Each stride
contains two steps; cadence is shown in steps/min. Heading is local to each
stride. The dot follows the tag; shoe rotation is interpolated continuously, with
independently estimated shoe references eased over 150 ms at stride joins.
The shoe mount is illustrative, and a tag on
the shin measures shin rotation. Height error is retained rather than forced
flat. Early/late differences can reflect pace, terrain and mounting.

### Walking report

```sh
bladetag walking-report sessions -o walking.html
bladetag walking-report sessions/session-20261115-110445 -o supermarket-walk.html
```

Open the self-contained HTML locally; it works offline. A folder of sessions
includes only recordings labelled walking. Select a walk to inspect GPS pace,
heart rate, route, accepted strides, gait distributions, and speed-matched
first/second-half changes. Scatter controls compare stride measures; shoe
summaries compare the same labelled foot at 4.5 km/h, with each walk weighted
equally. Single-walk groups cannot establish a shoe effect.

Keep the run and cooldown in one **Walking** recording. Under **Explore a walk**,
**Running & walking** estimates time, distance, pace, mean heart rate and HR
coverage for each type of movement. Running starts at 7.2 km/h sustained for
15 seconds. Slower spells under 5 seconds within a run are included if speed
stays at or above 1.8 km/h. Other movement above the walking threshold counts
as walking. Fast walks and slow runs may be misclassified. Missing GPS speed
is excluded and the original recording stays intact.

**Automatic laps** looks for at least two similar loops of 100 m or longer
crossing the same line in the same direction. It keeps the longest sequence
per continuous stretch of valid GPS. Lap distance uses the same integrated
speed as the session total. Lap times and pace include pauses. Partial laps
and distances outside the detected sequence still contribute to the session
total. The crossing line is inferred from the route and may differ from the
track's start line. Regenerate an existing report to see the new sections.

GPS/HR-only walks remain useful context but have no gait estimates. Simulated
tags, unreliable clock fits, samples outside the recording, and strides touching
sensor saturation are excluded. GPS distance covers valid intervals only;
accepted strides are not a complete step count. Landing acceleration is a sensor
estimate, affected by pace, surface and mounting, rather than a cushioning test.

The report also marks exploratory stair-like bouts and their timing relative to
long GPS gaps. It looks for repeated signed vertical movement with short strides
and compares standard and relaxed foot-plant detectors. Relaxed-only findings
are less reliable. Quiet feet can mean standing still or standing on an
escalator/lift; those cannot be distinguished here. Unflagged intervals are not
confirmed level walking, and the gait/shoe summaries still mix terrain.
A short staircase may contain fewer than the four strides required for a bout.
The flags also cannot reliably separate stairs from hills. Optional
`terrain-review.json` beside a session can preserve reviewed `notes` and
`intervals` (`start_s`, `end_s`, `label`, `evidence`); these are displayed separately
from automatic detections and embedded in the offline report.

**Walking.** When the tag is worn walking, the summary also gives the stride
length (from one plant of the tag's foot to the next; a step is about half
of it), the walking speed, the distance compared with GPS, and the gait:
the share of the stride with the foot on the ground, the foot's pitch at
heel strike and toe-off, how hard it lands and how high it swings. The HTML page
gets a step panel and `--strides` writes every stride. It integrates the
IMU between foot plants, resetting the velocity to zero at each one
(`src/bladetag/walking.py`). On the first real walks it agreed with GPS to
1 % where GPS was accurate (±4 m). It only works when the foot actually stops:
gliding skates never do, and their road vibration keeps them from being
mistaken for a planted foot, so skating sessions report no strides. Only
sessions marked walking (or not marked at all) get the stride section.

**Comparing shoes.** Mark the walks with the shoes they were done in, then
put them side by side:

```sh
bladetag label sessions/session-20261109-* --activity walking --gear "Brooks Ghost 15"
bladetag compare sessions/session-2026111*          # grouped by gear
bladetag compare SESSIONS... --speed 5 --csv walks.csv
```

`compare` gives stride length, stance share, foot angle at heel strike and
toe-off, impact and lift for each walk at one common speed (strides within
1 km/h of it, each measure shifted along its fit against speed, since nearly
everything in a stride changes with pace), the mean per pair of shoes, and
the spread between walks in the same pair. A difference between shoes only
means something if it's clearly bigger than that spread: record 2–3 walks
per pair on the same route, alternating, with the tag in the same spot on
the shoe. See [PLAN-activities.md](../PLAN-activities.md#comparing-gear-eg-shoes).

Note down what you did and when (stand still, 10 easy strides, 10 hard
strides, ...), so the ranges can be found again afterwards. Times are
seconds since the session start, as in `analyze --raw-at`.

In a notebook:

```python
from bladetag.explore import load, cadence_track, psd
df, fs, gps = load("sessions/session-...")   # one row per sample, in g and dps
```

`--export` writes the same table to `.csv` (or `.parquet` if pyarrow is
installed).

## Analysis

```sh
bladetag dump SESSION             # raw contents: packets, gaps, clock fit, battery
bladetag analyze SESSION --plot overview.png --raw raw.png --csv strokes.csv
```

`SESSION` is a session folder or its `.zip` export, from either this recorder
or the Android app.

`analyze` follows the session's activity: skating gets the push analysis
below, walking the stride and gait summary (`--csv` writes every stride).
Sessions recorded before the activity existed are `unknown`; give
`--activity skating` or mark them with `bladetag label SESSION --activity
skating`. Cycling gets a GPS and heart-rate summary; use the cycling report
below for the interactive page.

What it does (`src/bladetag/analysis.py`):

1. **Clocks:** fits the true sample rate (`timestamp_us` against
   `sample_index`) and maps tag time onto the receiver clock using the lower
   envelope of the receive delay. Packets that were buffered during a link
   drop don't affect the fit.
2. **Ground contact:** high-frequency acceleration (road vibration, above
   20 Hz) is only present while the wheels are on the road. The threshold is
   found per 60 s block, so it adapts to the surface.
3. **Stroke cycles:** one cycle of the tag's foot runs from one wheel
   set-down to the next. These are cross-checked against |gyro| peaks from
   the recovery swing. If the two disagree (e.g. a damped cuff mount with no
   clear vibration), the gyro peaks are used and contact/air is flagged as
   unreliable.
4. **Metrics per cycle:** period, push rate (2× this foot's cycle rate, since
   feet alternate), contact time, air time, GPS speed, and distance per push
   (speed × period / 2).
5. **Session:** medians, a per-km table, and fatigue drift: the first 20 %
   compared with the last 20 % of the distance (or of the time, without GPS).

The plots: `--plot` shows push rate + speed, distance per push, speed vs push
rate and contact share over the session. `--raw` shows ~10 s of raw signal
with the detected contact phases and cycle starts, to check the detection.
Use `--raw-at SECONDS` to pick the window.

## 3D replay of the skate

```sh
bladetag viz3d sessions/session-20261108-1* -o strokes3d.html --open 114922
```

Writes one page with every skating session given: a 3D skate (three 110 mm
wheels, the tag on the boot) replaying each stroke at ¼ speed, a timeline of
GPS speed with a dot per stroke (sideways sweep, inside edge, toe out, push
rate, distance per push or lift), and the typical stroke from the first 20 %
of the session drawn over the one from the last 20 %, with a table of the
changes. Views: *skater frame* (the skate relative to you, as a camera riding
alongside sees it), *over ground* (the road streams past at the real speed)
and *typical stroke*. Space plays and pauses, ←/→ jump a stroke, and clicking
the timeline jumps there. three.js and the fonts load from a CDN.

How it works (`src/bladetag/viz3d.py`):

1. **Orientation:** a Mahony filter on gyro and low-passed accelerometer,
   then a tilt correction so the world-frame acceleration averaged over 3 s
   is vertical. Pushing biases the plain filter by ~15°.
2. **Path per stroke** (set-down to set-down, from the analysis above): the
   acceleration is integrated twice. Horizontally the stroke is taken as
   periodic and the skater's own speed is removed. Vertically only the air
   phase is integrated; the wheels are on the road otherwise.
3. **Skater frame:** the path's long axis is sideways, and the way the skate
   moves while its wheels are down is outward (which foot the tag is on gives
   the sign). This also gives the tag's mount on the skate, with no setup:
   on 4 sessions every stroke agreed to 0.97 or better.
4. **Wheel check:** wheels only roll along the skate, so while they're down
   the skate points where it's going (GPS speed plus its own sideways
   motion). That calibrates the skate's yaw on the tag. On the first skate
   (2026-11-08) it corrected +10° on the left foot and −12° on the right,
   and the skate's yaw then follows the direction of travel with r ≈ 0.7.
5. **Level frame:** all three wheels are on the road while they're down, so
   the skate can't pitch then. The orientation is corrected for the 3–5° of
   pitch it showed during contact (interpolated through the air phases) and
   the path is integrated again.
6. **Edges:** while the wheels are down, the half of each wheel that's on
   the road lights up: the outer half on the outside edge, the inner half on
   the inside edge, both when flat. "Flat" is how the skate sat while you stood still, averaged over
   every stop that day with the same tag on the same foot (stops differ by
   3–5°), so rolls within 4° of it count as neither edge. On the riverside
   legs the skate set down on its outside edge (~10°) for about half the
   contact, then rolled onto the inside edge for the push (30–40°): a double
   push. On the road legs that outside phase was mostly missing.
7. **Drawing:** the measured path is the tag's, on the front of the boot, so
   the skate is drawn with its tag on that path: when the heel lifts first,
   the tag barely rises while the back wheel comes up. The lowest wheel is
   kept on the road while the wheels are down and above it in the air.

`viz3d.stroke_motion(sess)` gives the same numbers per stroke as a table
(`stroke` = row in `analyze().strokes`): sideways sweep, outward reach,
fore-aft range, lift, inside edge, outside edge and the share of the contact
on it, toe out and peak outward speed. On the
first skate: sweep 0.7–1 m (it includes body sway), inside edge 30–38°, toe
out ~12°, and lift only 1 cm or less. The simulator's 7 cm lift comes out at
6.4 cm, so the recovery really does stay that low.

## Comparing skating sessions

```sh
bladetag report sessions/session-20261108-1* -o report.html --title "Riverside, 8 Nov"
bladetag report sessions -o all.html --csv strokes.csv   # every session in the folder labelled skating
```

Measures every stroke of every skating session given (`src/bladetag/skating.py`)
and writes one self-contained page (`report.py`, `report.html`; data
embedded, works offline) with:

- **Findings in words**: out and back on the same road compared, start vs end
  of the longest session, soft or hard strides, and what to change in the next
  recording to answer what this one couldn't (e.g. foot and direction
  confounded). Then *quick answers*: does speed go with push rate, with
  distance per push, with a wider or harder push, and so on, each with a
  button that plots it.
- **Any measure against any other**: one dot per stroke, a fit and Spearman r
  per session, optionally with each session's median removed.
- **Correlation matrix**, *within a session* (each session's median removed
  first: what a stroke-to-stroke change does) or *pooled* (also picks up
  whatever differed between sessions: wind, foot, fatigue, road). Click a
  cell to plot it.
- **Along the way**: any measure over the whole outing, sessions in order.
- **Map**: strokes coloured by that measure, set off to the right of the
  direction of travel, so out and back sit side by side like lanes.
- **Same place, compared**: strokes from two sessions within 15 m of each
  other, going the same or opposite ways. Same road and slope, so what's left
  is wind, tiredness, the foot and technique.
- **At one common speed**: each session's medians moved along their
  within-session fit against speed, since speed changes nearly everything.
- **Coasting**: speed lost per second while not pushing, which is where wind
  shows up most directly.

Per stroke, on top of the analysis above: GPS speed, heading, position and
speed change; **set-down impact** (peak of the 15 Hz low-passed |a| just after
the wheels land, so road vibration doesn't count); **push-off peak** (the
same at the end of the contact: the kick, the hardest moment of the stroke);
**swing speed** (peak rotation rate in the air); **road vibration** (RMS above
20 Hz while rolling); and the foot path from `viz3d.stroke_motion` (outward
reach, sideways sweep, push speed, inside and outside edge, toe out,
fore-aft). **On outside edge** is the share of the contact more than 4° onto
the outside edge: high in a double push, where the skate lands on its outside
edge and runs in under the body before rolling over and pushing out. "Flat"
for the edge angles is shared by the day's sessions with the same tag on the
same foot (`viz3d.shared_rest_up`), as on the viz3d page.

The equal-effort wind estimate in the out-and-back finding assumes the same
power both ways, an 80 kg skater, CdA 0.4 m² and Crr 0.006 (`report.RIDER`).
It's a lower bound when the slow way also took harder pushes.

What the first out-and-back (2026-11-08, 1137 strokes, tag on the left foot
out and on the right foot back) showed:

- Speed went with distance per push (r = +0.81 within a session), not with push
  rate (+0.03). Faster strokes were longer, not quicker.
- A quicker cadence came with a narrower push (outward reach r = −0.85) and
  a harder kick (+0.38). Neither the kick (−0.03) nor the landing (−0.06)
  changed the distance per push; a faster outward push speed did (+0.52).
- Landings were soft (1.8 g median); the push-off kick was about 6 g.
- On the riverside path about 45 % of the contact was on the outside edge
  (a double push, the skate moving 10-17 cm inward first); on the road about
  10 %. More of it went with more distance per push (+0.41).
- Coming back on the same 2.2 km: 17 % slower at 4 % lower push rate, with
  17 % wider pushes and 19 % harder kicks. The speed alone means at least
  ~3 km/h of wind. The tag changed feet at the turn, so left vs right can't be
  separated from the direction; next time keep one foot for a whole
  out-and-back.

## Comparing cycling sessions

After syncing recordings from the phone, run this from the repository root.

```sh
host/.venv/bin/bladetag cycling-progress sessions -o sessions/cycling-progress.html
```

Open the offline page to compare uphill heart rate. Each speed and grade
range needs at least a minute per recording on two or more local dates.
The report uses complete five-second intervals with moving GPS speed, valid
heart rate and an estimated grade from smoothed GPS altitude. Intervals
can be scattered across different climbs. Compare the sensor names, time
in each range and ride conditions before interpreting differences.
Pass specific folders or ZIPs instead of `sessions` to narrow the comparison.
Simulated and non-cycling sessions are skipped. Copies with identical start
timestamps count once, with the first copy taking precedence.

The ride log includes the largest climb by elevation gain and its vertical
speed including stops. With crank data it also shows the cadence change
on that climb and minutes below 55 rpm across all grades of at least 3%.
This report uses recorded crank timing without any per-ride lag correction.

Both cycling reports include the optional Android **Ride review**. Check
these personal notes before sharing the HTML. For older recordings you can
save the contents of the [`ride_review` object](../PROTOCOL.md) in
`ride-review.json` beside `session.json`. This local file is only read when
the phone review is absent. Remove it once you've moved the notes to the
phone so they don't reappear after clearing a review.

## Cycling ride report

```sh
bladetag cycling-report sessions/session-20261116-103912 -o sessions/cycling.html
bladetag analyze sessions/session-20261116-103912 --json
```

`cycling-report` writes a self-contained local page, with no network or map
tiles needed. It follows the skating report's approach: findings in words,
a linked speed and heart-rate timeline, a route coloured by the selected
measure, comparisons of speed, heart rate and estimated cadence, stops and
kilometre splits. Select a time
range to inspect part of the ride. A behavior table compares speed, HR and
cadence using separate 30-second moving blocks, both across the ride and
before/after its longest break. It includes practical repeat-ride experiments;
these associations do not establish an efficient cadence or a causal effect.
The page includes the recording's quality
and the calculation methods; missing data stays missing.

### Comparing sensors on one ride

For rides recorded with two HRMs, the same `cycling-report` command adds
**Heart-rate monitors**. Both lines use one bpm scale. Zoom by selecting
a time range in **Along the ride**. The comparison cards always cover the
full ride. They show simultaneous usable time, the signed difference
(second minus primary), mean absolute difference and agreement within
5 bpm. Only the primary supplies the regular ride statistics. Check each
sensor's unavailable time for dropouts or poor contact.

An exploratory timing estimate compares ten-second changes over offsets
of ±15 seconds. It requires at least 120 paired changes, variation of at
least 2 bpm (standard deviation), a correlation of at least 0.6 and a peak
clear of other offsets by 0.02 outside ±2 seconds. A positive lag means the
second monitor trails the primary. Reception delay and device smoothing
can contribute. With a crank sensor the page flags runs of at least six
complete five-second bins where one monitor stays within 3 bpm of crank
rpm or twice rpm and disagrees with the other by at least 10 bpm. Select a
flag to inspect it. These are clues for investigating cadence lock.

Choose **Wheel speed** in **Along the ride** to compare wheel and GPS
speed when available. GPS still supplies distance and gear estimates.
`load_session()` keeps the original `heart_rate` and `cycling_csv` and
exposes optional `second_heart_rate` and `wheel_csv` in both folders and ZIPs.

Distance comes from GPS speed integrated over time, with poor fixes and long
gaps excluded, rather than adding position jitter at stops. Heart-rate averages
are weighted by time, reject zero BPM and lost skin contact, and don't bridge
long gaps. Speed and heart rate together describe the ride, but don't measure
power or isolate wind, slope or fatigue. No training zones are inferred.

When crank data is missing, a foot-mounted tag can give an experimental
pedal cadence (one revolution of the tagged foot, without the skating ×2).
Only clear repetition while moving with reliable GPS is accepted. Uncertain
windows stay unclassified; they do not automatically count as coasting.
Metres per crank turn is speed divided by cadence, a development proxy rather
than a measured gear. Neither estimate has been checked against a bike cadence
sensor yet.

### Crank cadence and gearing

Use the same command for Android session folders and exported ZIPs. When
`cycling.csv` has timed crank revolutions, the report uses them instead of
foot-tag estimates. Cadence, pedaling time and cadence distribution work
without GPS. Select a time interval by dragging the crank traces. The gear
chart, matching times, linked route and comparison plots follow the selection.
**Export selected events** saves the aligned data to a local CSV. Double-click
the traces to reset. The page includes GPS coordinates, HR and the command
arguments, so treat the HTML as personal ride data.

From the repository root with the host package installed:

```sh
host/.venv/bin/bladetag cycling-report "$RIDE" -o sessions/ride.html
```

By default the report uses the matching `gear_profile` snapshot in
`session.json`. For a ride recorded before profiles were added, point it at a
[profile](../PROTOCOL.md) or the app's array of profiles. For example, to
inspect a slow climb and a possible shift, with a 2 s timing correction:

```sh
host/.venv/bin/bladetag cycling-report "$RIDE" -o sessions/ride.html \
  --bike-file sessions/gear-profiles.json --bike "Road bike" \
  --wheel-mm 2105 --lag-s 2 \
  --highlight "2:12:00-2:20:00=Climb" \
  --highlight "3:40:00-3:43:00=Downshift"
```

- Set `RIDE` to the recording path and adjust the name and intervals.
  `--bike` is optional for a file with just one bike. Overrides leave the
  recording untouched. Gear lines require a complete list of `chainrings`
  and `sprockets`. A cassette range alone cannot identify individual gears.
- Wheel circumference comes from `--wheel-mm`, then the profile, then the
  recorded `cycling.wheel_mm`. The last can be a default. The report checks
  sensitivity to ±1% changes. Positive `--lag-s` (default 0) moves crank
  timestamps earlier relative to GPS. Use a correction only when supported
  by the timing of the recording.
- Repeat `--highlight H:MM:SS-H:MM:SS=LABEL` for interesting stretches.
  The page compares thirds of each selection. To look for a shift, bracket it
  in the middle third with steady riding on both sides. The shift annotation
  needs 15–120 s per third, unique matches for at least 65% of each outer
  third on different sprockets of one chainring, similar speeds (within 5%)
  and a transition within 10 s. It is a candidate, not a shift counter.
- One interval contributes once, weighted by its crank clock duration.
  Gear estimates use GPS speed and a five-event stability check. The report
  separates a unique match from several possible gears within ±3%. CSV
  `nearest_index` is zero-based in ascending ratio order, or −1 for no
  match. Read the nearest tooth counts alongside `candidates`, particularly
  where two combinations have the same ratio.

**Climbs & shifts** maps uphill highlights of at least five minutes, over
300 m and 4% net grade. The map uses recorded positions offline. With a
complete drivetrain, the table scans the entire ride for sustained matches
on adjacent sprockets at ≥3% grade on both sides. Select a timestamp to see
the surrounding minute. This scan is separate from the comparison of thirds
above. It can miss shifts when GPS is noisy, gears overlap or shifts happen
in quick succession. Speed and cadence compare 10 s either side, while the
grade trend compares 30 s before and after using the ride map's smoothing.
The table shows changes around a shift, not losses caused by shifting.

### Ride map and elevation

```sh
bladetag ride-map sessions/session-20261122-001025 sessions/session-20261122-064843 -o sessions/rides.html
```

For rides with only phone GPS and heart rate. `ride-map` draws the route on a
basemap, coloured by speed, heart rate, grade or altitude. Below it is an
elevation profile with heart rate or speed overlaid, then the detected climbs
and speed and heart rate by grade band. Hover the map or the profile to see
the same point in both. Drag across the profile, or click a climb, to select
a stretch; the map zooms to it and the totals below the profile cover only
that stretch. Rest stops of 5 minutes or more are marked as violet numbered squares and
listed with their time, length, altitude, heart rate on arrival and the
lowest heart rate during the stop, and how far you rode since the previous
one. A stop broken by a short shuffle (under 90 s and 150 m) counts as one
rest; waiting at the start or the finish of a recording doesn't count. The
Climbs and Rests checkboxes hide those markers on the map and the profile
(remembered in the browser). Click the route or the profile to mark a point. Marks are
lettered A, B, C… on the map and the profile and listed under the profile,
where you can name them, remove them, see the distance, time and climbing
from the previous mark, and select the stretch between two marks. They are
saved in the browser's local storage by time of day, so they survive
regenerating the page and show in both the ride and its whole-day view. They
don't go into the session folder, and another browser (or the web library,
which is a different origin) has its own marks.
`--photos DIR_OR_FILES` adds the day's photos (JPEG, PNG, WebP). Each is
placed on the route by its capture time, so photos taken in a tunnel land in
the right place too. A photo taken while no ride was recording, up to an hour
before, after or between rides, uses its own GPS position and gets a dashed
border. Phones usually save the capture time without a time zone. The page
takes the zone from `OffsetTimeOriginal` when it's there; otherwise it tries
offsets until the photos' GPS positions fall on the track, and falls back to
this computer's zone. The photos show as round thumbnails on the map (nearby
ones grouped with a count) and as white dots on the profile. Below the marked
points there's a gallery grouped by ride, and a viewer with ←/→/Esc that shows
km, altitude, speed, heart rate, grade and any climb or rest at that moment.
Small thumbnails go into the page (about 12 KB each). Full-size images are
linked relative to the page and never copied, so keep the page where it can
reach the photos, for example both under one folder served with
`python -m http.server`. The Photos checkbox hides them on the map.
Several sessions go on one page with a ride selector, and the
other rides show faintly on the map. Each day with two or more rides also gets
an "All rides of <day>" entry, selected first, that joins that day's rides end
to end. Distance continues from ride to ride, the profile marks where each ride
starts, and the time between rides counts as neither elapsed nor moving time.
Days are calendar days in the time zone of the computer that generates the
page.

The basemap tiles come from Esri (dark, topographic, satellite) or
OpenTopoMap. Those work from a local file without an API key; CARTO serves
"API key required" tiles and OpenStreetMap blocks requests without a
Referer. Opening the page tells the tile provider the ride area. Pick "None"
to draw the route without tiles; everything else works offline.

GPS drops out in tunnels. When that happens, the rest of the bladetag tools
count no distance and the profile shows a cliff, so `ride-map` fills each
blackout along OpenStreetMap roads. It takes the shortest road path between
the last good fix before the gap and the first good fix after it, and spreads
the time evenly along that path at constant speed. Roads tagged as closed to
bicycles are avoided unless the implied speed fits them better. Inside a gap,
and for 10 s on either side where GPS altitude near a portal is unreliable,
the altitude is a straight line between the portals. The command prints every
gap with its road name and tunnel share so you can check it, and the page
lists them too. Gaps under 50 m are stops, and the position is just held.
Only small boxes around the gaps go to the Overpass API, in one request per
ride, and the answer is cached in `~/.cache/bladetag/osm`. With `--no-osm`, or
when Overpass can't be reached, a gap's distance is the speed around it times
its duration, drawn as a straight line. Distances then differ from
`cycling-report`, which still leaves gaps out.

Elevation is the phone's GPS altitude, the height above the WGS84 ellipsoid,
which differs from sea level by up to tens of metres. It is smoothed along
distance (±60 m median, then mean). Climbing totals add the legs between
turning points at least 3 m apart, and grade is the rise over ±100 m. A climb
gains at least 25 m at 2 % or more, and dips under 10 m don't split it. These
are estimates without a barometer; short steep ramps get flattened.

### Cycling in 3D

```sh
bladetag cycling3d sessions/session-20261116-103912 -o sessions/cycling3d.html
```

This local, offline page replays reconstructed foot-tag loops with an
illustrative shoe, an orbitable camera, a cadence timeline and early/late
typical loops. Drag to orbit, scroll to zoom, click the timeline or use ←/→
to choose a retained turn. Playback advances through retained turns in order,
skipping the time gaps between them, and restarts after the last turn. The
typical-loop view repeats its early/late comparison. Space plays/pauses; the
phase slider scrubs a turn.
The right and left foot are not synthesized together. An optional schematic
bike provides a size reference with an assumed 175 mm crank.

The acceleration is rotated using the IMU orientation and integrated with
periodic boundary conditions for each accepted turn. This removes drift and
constant velocity; it does not force a circular pedal path. Horizontal heading
comes from the loop's principal axis, not a measured bike heading. Paths show
the tag's movement; shoe mounting, absolute foot angles and actual crank
geometry cannot be recovered from this recording alone. The page samples up
to 600 reliable turns and compares the first/last 20% of those; missing turns
are not labelled coasting. It includes all calculation assumptions.

## Simulated data

```sh
bladetag simulate /tmp/sim --duration 1800 --drop 600:20 --drop 1200:60
bladetag analyze /tmp/sim
```

`sim.py` is a rough kinematic model of one skate: glide, push onto the inside
edge, recovery in the air, set-down impact, and road vibration while the
wheels are down. The tag gets a random mount rotation. The model's output is
packed into a real session folder with a skewed sample clock, BLE latency,
link drops (buffered, and overflowing when longer than the buffer) and GPS.
`sim_truth.json` holds the true event times, which the tests compare against.
The model is only meant to exercise the code. Don't tune thresholds on it.

## Code layout

| File | |
|---|---|
| `protocol.py` | BLE protocol codec: advert, Info, Status, Data, Control |
| `session.py` | session folder writer/reader (`.bin` records, `session.json`, `gps.csv`) |
| `timesync.py` | sample-rate and tag→receiver clock fits |
| `link.py` | `TagLink` interface, bleak implementation, scanning |
| `recorder.py` | record loop: START/resume, logging, reconnect, STOP |
| `faketag.py` | in-process fake tag implementing the protocol state machine |
| `sim.py` | synthetic skating sessions |
| `explore.py` | raw-signal exploration: per-sample table, overview, spectra |
| `explore_html.py`, `explore_overview.html` | `explore --html`: the overview as one self-contained page |
| `walking.py` | strides and gait when walking (zero-velocity updates at foot plants), `compare` |
| `jlink.py` | J-Link test hook driver for the hardware tests |
| `analysis.py`, `plots.py` | analysis v1 and its plots |
| `skating.py` | skating measures per stroke (impact, push-off, GPS), correlations, speed matching, same-place pairs, coasts |
| `report.py`, `report.html` | `report`: several skating sessions on one page, findings in words |
| `ride_map.py`, `ride_map.html` | `ride-map`: GPS/HR rides on a basemap, GPS-altitude profile, climbs |
| `ride_photos.py` | `ride-map --photos`: EXIF time/GPS, time zone check, embedded thumbnails |
| `road_fill.py` | fills GPS gaps (tunnels) along OpenStreetMap roads for `ride-map` |
| `viz3d.py`, `viz3d_template.html` | `viz3d`: skate path and angles per stroke, the 3D replay page |
| `liveplot.py` | live plot during recording |
| `cli.py` | the `bladetag` command |

```sh
pytest           # protocol vectors, session round-trip, recorder against the fake tag, analysis vs sim truth, explore, walking, viz3d, report, ride map
```

The hardware tests in `tests/hw/` run against a real tag with a J-Link
(`make build-test ota-test test-hw` from the repo root) and are skipped
otherwise. See [tests/hw/README.md](tests/hw/README.md).

## Not done yet

- A real skate session, to tune the thresholds (vibration band, low-pass,
  minimum contact/air) and check them on frame vs. cuff mounts.
- Push vs. glide *within* ground contact. This needs the mounting orientation
  and edge angle (phase 9). v1 only splits contact from air.
- Two tags: the recorder handles one tag per run, and the analysis treats
  each tag separately. Left/right balance and timing are phase 8.
