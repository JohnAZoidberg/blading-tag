# android

Kotlin app that records a skate session: it connects to one or two tags,
starts and stops their recording, and logs the raw IMU stream plus phone GPS
in the session format from [../PROTOCOL.md](../PROTOCOL.md) §2. Phase 5 in
[../PLAN.md](../PLAN.md).

Plain Android SDK, no AndroidX or other dependencies, minSdk 33 (Android 13).

## Using it

The app follows Android’s light or dark theme. You can switch themes during a recording.

Leave the app open when you lock your phone to check stats when you wake
the screen. Opening the app can also wake the screen. Anyone holding the
locked phone can use the full app, including session history and settings.

0. Tap **Change** next to the activity to pick Skating, Walking or Cycling.
   Optionally select the
   **Skates**, **Shoes** or **Bike**: a name to compare them by later
   (`bladetag compare` on the laptop compares walks by shoes). Both go into
   session.json (`activity`, `gear`), are remembered for next time, carry
   over to Standby and to **Save and start new session**, and can be changed
   afterwards with **Edit**. Pick a saved bike or skate profile from the
   dropdown, tap **Add** to create one, or choose **None**. Walking keeps
   the free-text shoe field with previous names as suggestions.
   The live cadence unit follows the activity:
   pushes/min, steps/min or rpm.
1. Wake the tag by moving the skate. It shows up under **Tags** with its
   state, body location and battery. **Blink** flashes its LED so you can
   tell two tags apart, and **Body location…** stores where the tag is worn
   (foot, wrist, pants pocket, backpack) on the tag.
   **Stop** ends a recording that something else started (another phone,
   the laptop, or the tag's button) and drops what the tag still buffers.
   **Sleep** puts a tag that isn't recording into System OFF. It stops
   advertising and drops off the list until moving the tag or pressing its
   button wakes it (see [../firmware/README.md](../firmware/README.md#power-states-status)).
2. **Tags** is optional and remembered. Turn it off to record
   using phone GPS, a cycling sensor or a heart-rate monitor. No tag connection
   is attempted and tag cadence and motion charts are hidden. Save/start-new and Stop
   work as usual, and the session has an empty `tags` list. Standby still
   requires a real tag.
   Tags in range are ticked as they show up (at most two, preferring the
   ones used last time), so usually you just press **Start recording**.
   Tick or untick to choose others. Stand still for 2 s,
   then skate. The phone can go in your pocket with the screen off. The
   recording runs in a foreground service, and its notification has a Stop
   button. Untick **Record GPS** to record without location. The session
   then has no `gps.csv`, so there is no speed or distance per push. The
   choice is remembered. On devices without a GPS receiver, **Record GPS**
   is unchecked and grayed out. The live speed, distance and metres-per-cycle
   numbers and speed chart are hidden when GPS recording is off; with GPS
   on, they stay visible while waiting for a speed fix.
3. The recording screen hides Android’s system bars and fills the display.
   Swipe from a screen edge to reveal the bars temporarily. The main page
   sizes its readouts to the available space for heart rate, speed, distance
   and cadence, depending on the sensors enabled. Each live reading shows
   its unit in smaller text beside the number.
   The header shows elapsed time (h:mm:ss). GPS speed (km/h) comes first
   and is highlighted in green. For **Walking** with GPS on, **Current pace**
   appears below speed in minutes and seconds per kilometre. It uses the
   average GPS speed over the last five seconds of continuous movement.
   Below 1.8 km/h or without a fresh speed reading it shows a dash.
   Wheel speed follows the GPS readings, or comes first when GPS is off.
   Other sensors appear below the speed readings.
   The notification shows rate, speed and distance too.
   See [Live push rate](#live-push-rate).
4. Swipe left for the [automatic lap page](#automatic-laps) when the hint
   says **Swipe left for laps**. Otherwise the next page is the clock.
   The clock page shows a large local clock and elapsed time in hours and
   minutes (e.g. `1:25 hrs`). Current elevation appears only when a fresh GPS fix
   includes altitude. Swipe left again for details. Swipe right to go back
   one page at a time.
   Details include **Save and start new**, **Stop**, session highs, and GPS
   ascent and descent. The elevation totals count changes of at least 5 m to
   reduce GPS jitter. Trend charts show up to the last 15 minutes, and each
   tag's motion plot shows the last 10 s of gyro (tap for accel). **Home /
   Sessions / Info** returns when recording ends.
   Tapping either opens a confirmation: slide the left circle
   fully right without lifting. Releasing early, moving vertically,
   or waiting more than four seconds cancels the gesture. Recording continues
   until confirmed. Leaving the app dismisses the confirmation.
   **Save and start new** (also in the notification) saves the
   session so far and keeps recording into a new one, to separate movement
   patterns. The tags stay connected and only the files change, so nothing
   is lost at the cut. Use **Edit** after recording to set a description.
5. **Stop** sends STOP, waits for the tag to flush its buffer, and
   saves the session. Holding a tag's button for 2 s (until the red flash),
   then releasing also stops it; short presses during recording are ignored. The app notices
   and ends the recording (stopping the other tag too).
6. **Standby** (instead of Start recording) is for starting from the tag
   with the phone in a pocket. It waits in a foreground service, with a
   filtered BLE scan, for one of the ticked tags to advertise RECORDING.
   Then it records from all ticked tags (starting the other one) with the
   same GPS setting, picking up the pressed tag's buffer. Once the phone has
   a tag's data, it blinks the tag blue for 2 s. Holding a tag's button for
   2 s, then releasing ends the session, and the app goes back to waiting. **Leave standby**
   (in the app or the notification) ends it. Arm it while the app is open:
   Android only lets a foreground service use GPS from the background if it
   was started from the foreground.
7. Under **Sessions**, each session shows its local start date and time,
   activity and gear, plus
   duration and GPS distance when available. A globe, bicycle, heart and foot mark
   recorded GPS, cycling sensor, heart-rate and tag data. **Edit**
   changes a session's description, activity, gear and each tag's body
   location, **Share** zips a session into
   `Downloads/blading-tag/` and opens the share sheet, and **Delete** removes
   it from the phone. Sessions from the simulated tag say **SIMULATED**
   (`"simulated": true` in session.json), so they aren't mistaken for real
   activities.

   For cycling, **Sessions → Edit → Ride review** lets you log leg fatigue
   and breathing difficulty separately (1 easiest, 10 hardest), food before
   and during the ride including stops, total drinks in mL, temperature in °C
   and comments. Return the next morning to rate recovery (1 exhausted,
   10 fully recovered). Everything is optional. Choose **Unset** or clear
   text to remove an answer. The review appears in recorded stats and travels
   with the recording when you share it, even if you later change activity.

If the link drops mid-session, the app reconnects as soon as the tag is back
in range. The tag buffers in the meantime (PROTOCOL.md §1.9). If the tag is
found READY after a reconnect (for example it rebooted, or was gone for more
than 5 minutes), the app starts it again rather than lose the rest of a long
skate. The new `session_id` is visible in the logged Status records.

### Bikes and skates

Open **Settings** to add profiles or tap a profile to edit or delete it.
The app remembers your selection separately for cycling and skating. Previous
bike and skate names are available as profiles. Only the name is required.

- **Bikes** can store tire size, measured wheel circumference in millimetres,
  front chainring tooth counts (e.g. `50, 34`), cassette model and rear
  speeds. Enter a
  cassette range (e.g. `12–28`) or list each rear sprocket's tooth count
  (e.g. `11, 13, 15, 17, 20, 23, 26, 30`). Leave unknown fields blank.
  The tire label alone does not change wheel speed calibration.
- **Skates** can store wheel diameter in millimetres and the number of
  wheels on **one** skate (e.g. 110 mm and 3).

Recordings keep a copy of the selected profile in `session.json`, even if
you later change or delete the profile. To assign a profile to an existing
ride or skate, use **Sessions → Edit**. When the saved setup differs from
your current profiles, the dropdown marks it **(recorded)**. Changing this
selection leaves the recorded sensor readings and calibration intact.

For one-time setup via ADB, place a JSON array of
[`gear_profile` objects](../PROTOCOL.md) in
`Android/data/app.bladingtag/files/gear-profiles.json` before launching the
app. The first successful import adds profiles by name, keeping any existing
saved profiles and selections. Later starts ignore this file, so deleted
profiles stay deleted.

### Automatic laps

Record **Walking** (including runs) or **Skating** with GPS. No tag, heart
monitor or track setup is required. After two similar complete loops in the
same direction, the app counts both and adds a page between the main readings
and clock. Swipe left once from the main readings for completed laps, the
current timer, previous and average lap times and average lap distance.
**Settings → Vibrate on automatic laps** is off by default. When enabled,
the phone requests one short vibration at confirmation and one per lap after
that, subject to Android vibration settings.

Open **Sessions → View → Stats** to see **Automatic laps** above the timeline,
including time, distance, pace and mean primary heart rate. A dash means no
heart rate was available and an asterisk marks less than 50% coverage.
The app replays GPS fixes when opening a recording, so older sessions work too.

The app looks for repeated circuits of 100 m to 5 km. It compares paths at
equal fractions of distance, so cooldown laps can be slower. Times include
pauses. GPS speed supplies distance as usual, including partial laps in the
session total. The inferred crossing line can differ from the marked start or
the laptop report's choice. Poor fixes or gaps over five seconds interrupt
detection. Completed laps remain and the current timer shows a dash until
the app recognizes a circuit again. **Save and start new** resets the count.

### Live route map

While recording with GPS enabled, swipe left to the details page to see the
route after the first GPS fix. The map adds fixes as
they arrive. Pan or zoom on the map, and swipe right outside it to return to the
clock. If street tiles are unavailable, the app shows an offline route plot.

### Live push rate

Push rate is computed on the phone once a second, with the same method as
`cadence_track` in `bladetag explore`: the autocorrelation of the gyro vector
over the last 8 s, decimated to 50 Hz. It doesn't depend on how the tag is
mounted and has no thresholds to tune. The repetition period is one cycle
of the foot the tag is on (a stroke, a stride, a crank turn). Skating and
walking alternate feet, so pushes/min and steps/min are twice that foot's
cycles; cycling shows them as rpm; with no activity given it shows one
foot's cycles/min. It's shown only while moving (gyro RMS > 30 °/s)
and repetitive (autocorrelation > 0.5), so standing or rolling without
pushing shows "–". With two tags it's their mean. Distance integrates GPS
speed between fixes, like the host analysis; metres per push (step, crank
turn) is speed divided by that rate, from 3 km/h up.

To check the port against the host on a real recording:

```sh
cd ../host && .venv/bin/python live_parity.py ../sessions/<session> /tmp/parity.csv
cd ../android && LIVE_PARITY_CSV=/tmp/parity.csv ./gradlew :app:testDebugUnitTest --tests '*matchesHostCadenceTrack' -i
```

On the two 2026-11-07 walks, every repetitive window agreed with the host
within 5 % (445 of 445 and 102 of 102).

### Simulated tag

Debug builds also list a **Simulated tag**. It produces byte-exact protocol
packets at 200 Hz (with a sample clock that runs 0.4 % fast and a fake
stroke pattern at 60-80 pushes/min that drifts slowly), so the app, the session files and the analysis can
be tested without hardware.

## Building

Needs the Android SDK (platform 36) in `~/Android/Sdk`, and any JDK 17+.
Gradle downloads a compiler toolchain if needed.

Local debug and release builds show a purple launcher icon with a `>_` mark.
The GitHub workflow passes `-PgithubRelease=true` to use the dark green icon
for both published channels. This is a visual cue only. Signing happens after
the APK is built.

```sh
make test     # unit tests: PROTOCOL.md hex vectors, .bin/.json writers
make flash    # build, install and launch on the phone
make install  # install the existing debug APK
make pull     # copy sessions from the phone to ../sessions/
make help     # everything else: log, crash, screenshot, wireless pairing
```

When ADB sees multiple devices, `make install` lists them and prints a command
for each available target. Use the same serial with `make flash SERIAL=...`
to build, install and launch on that device.

Sessions are stored in `Android/data/app.bladingtag/files/sessions/` on the
phone, which `make pull` reads over adb. It copies new sessions, and the
session.json of the ones you have, so edits made in the app (notes, activity,
gear, body location) arrive too. The phone wins: don't edit session.json on
the computer, `make pull` overwrites it.

## Code

| File | What it does |
|---|---|
| `Protocol.kt` | UUIDs, Info/Status/Data/advertising parsers, Control commands |
| `SessionFiles.kt` | `tag-*.bin`, `gps.csv` and `session.json` writers |
| `TagLink.kt` | Base for one tag in a recording: logs payloads verbatim, keeps live counters (gaps, measured rate) |
| `LiveSignal.kt` | The last 30 s of a tag's motion at 50 Hz, push rate by autocorrelation, the per-second trend |
| `LapDetector.kt` | Automatic GPS circuits for live recording and saved-session replay |
| `LivePanel.kt` | Recording details: session highs, elevation totals, trend charts and motion plots |
| `PlotView.kt` | Small Canvas line chart used by the live panel |
| `GattTag.kt` | The real tag over BLE: connection setup, GATT operation queue, START/STOP, reconnects |
| `SimulatedTag.kt` | The fake tag for debug builds |
| `RecorderService.kt` | Foreground service: owns the links, GPS, files and wake lock; standby scan |
| `MainActivity.kt` | The one screen: scan, start/stop, live view, sessions |
| `Sessions.kt` | Listing and zip export of recorded sessions |

## Status

- Tested on a Fairphone 6 (Android 16) with the simulated tag: a recording
  with the screen off had no gaps, and the files decode with `host/`'s
  `bladetag.protocol`.
- Records from the real tag: two walks with GPS on 2026-11-07 (tag on the
  ankle), plus Stop on a recording the laptop started. No skate session
  yet.
- Live push rate, trend charts and motion plots: checked on the phone with
  the simulated tag, and the push-rate method against the host on the real
  walks. Not yet seen on a skate session.
- Not done yet: firmware updates from the app (use nRF Connect Device
  Manager for now), START parameters other than the defaults.

### Cycling speed and cadence

The Android recorder supports a single Bluetooth LE Cycling Speed and Cadence
sensor (including a combined sensor) or two separate sensors. The Magene
S314 uses one mode at a time. Set the mode in
Magene Utility and disconnect it there before recording.

1. Tap **Cycling speed / cadence** and select **Automatic · first available**.
   Spin the wheel or crank to wake the sensor. Tap the button again to pick a
   specific nearby sensor if there are several. Choose **Off** to disable it.
2. For two sensors, choose the specific **crank** device first. Tap
   **Add separate wheel sensor** and select the other device in speed mode.
   Wake them one at a time to identify identical models by address.
   The wheel picker can swap the two roles or turn off the second sensor.
   Automatic selection returns to single-sensor mode.
3. For speed mode, set **Wheel circumference** to the distance in millimetres
   the wheel travels in one full turn. A selected bike's circumference takes
   precedence. If unspecified, the Home screen offers a separate setting
   that defaults to 2105 mm. Cadence mode ignores this setting.
4. Start recording. Turn off **Tags** if riding without a tag.
   Wheel speed (km/h) or crank cadence (rpm) appears after two distinct events.
   Swipe left twice for connection status and mode warnings. Recording continues
   if either sensor is absent. GPS remains the source of ride distance.

Open a saved session to see **Crank cadence** (rpm) or **Wheel speed**
(km/h) on the timeline when readings are available. Each has its own
checkbox, separate from GPS speed and tag cadence. **Stats** groups ride metrics under
**Overview**, **Elevation** and **Pedaling** when available. **Pedaling** shows crank
revolutions, estimated pedaling time and average, median and peak crank
cadence. Average and median are weighted by pedaling time. The app counts
each new crank event once, so repeated readings while coasting add no time.
A single turn without a valid rate counts toward revolutions only.

Session exports
include `cycling.csv` with phone elapsed nanoseconds, cumulative revolution
counts, event times in 1/1024 s ticks, derived readings and raw BLE packets.
In two-sensor mode, crank data stays in `cycling.csv` and wheel data goes to
`cycling-wheel.csv`. Blank values mean unavailable. The sensor addresses and wheel circumference
are in `session.json`. The [host cycling report](../host/README.md#crank-cadence-and-gearing)
uses crank events from this CSV and the saved bike profile to estimate gear
ratios and show time in each gear.

### Temperature and humidity

Enable **Temperature and humidity**, wait for a broadcast, then tap the picker
and choose your sensor by Bluetooth address and readings. The app remembers
that address. Until you choose one, rides record without environmental data.
No pairing is needed. Use [BTHome v2](https://bthome.io/format/) with encryption
off and temperature and humidity in the same advertisement. On ATC_MiThermometer
choose BTHome instead of Xiaomi, ATC or Custom. Anyone nearby can read these
broadcasts.

Recording details show the latest reading and its age. Each session includes
`environment.csv` with phone elapsed nanoseconds, °C and relative humidity
in percent. Repeated broadcasts with the same packet ID and readings are
collapsed. The sensor address is saved in `session.json`.

### Optional BLE heart-rate monitor

Turn on **Heart-rate monitor** before Start or Standby. Use the button
below it to choose a discovered standard BLE HRM, or let the app use the first
available one. Before starting, the screen shows whether the selected monitor
(or any HRM in Automatic mode) has advertised within the last 15 seconds.
“Available nearby” means discovered by Bluetooth; the actual connection and
measurement start with recording. The picker lists recently seen monitors.
The checkbox and explicitly chosen monitor are remembered; Automatic stays
automatic across recordings and reconnects. Keep
the strap awake and disconnect other readers if it cannot be found. If its BLE
address changes, choose **Automatic: first available HRM** again. If an older
app version remembered a monitor you never explicitly selected, choose Automatic
once to clear that saved address.

For two monitors, choose a specific **primary** monitor, then tap **Add second
HRM** and select the other device. Use either picker to swap the roles, or
choose **Off** in the second picker to keep only the primary. Automatic
selection clears the second monitor. The primary supplies summary statistics,
live sharing and normal ride analysis even if it drops out. Both monitors
have their own live reading, connection status and line on the heart-rate
chart. In a saved recording, toggle either line on the timeline to compare
them on the same scale. The two cycling sensors can be used at the same time.

The foreground recording service connects independently of the tags and GPS.
It retries failed scans/connections/subscriptions and dropped links automatically,
with a 10 s retry delay and 30 s scan/setup/no-notification timeout. Every new
connection subscribes again. The live panel shows bpm, or an unavailable value
with contact/stale/reconnecting status; readings become stale after 5 s.
While recording with HRM enabled, a **Heart rate, bpm** chart shows the last 15 minutes alongside the other live charts, including in recordings without tags or
GPS. It updates once a second and leaves gaps for stale, invalid, zero-bpm or
no-contact readings. Save and start new resets the chart for the new session.
A missing HRM never blocks or ends the tag recording. Standby connects the HRM
when a tag starts recording and releases it when recording ends.

`heartrate.csv` stores reception timestamps, bpm, contact state, optional energy,
RR ticks and raw measurement bytes (PROTOCOL.md §2.5). The second monitor
uses `heartrate-secondary.csv`. Splitting keeps connections and opens fresh
files. Export and pull include both streams, including personal measurements
and device identifiers.

## Temporary route links

Set up the [sharing service](../web/NIXOS.md) first. Enter its HTTPS
origin and creation key in the app when creating your first link. The
app remembers them in private preferences. Keep the creation key private.

1. Record with GPS enabled. Swipe left to the details page and tap
   **Share live location**. GPS position, speed and altitude are included
   when available. Choose heart rate and tag cadence separately if enabled.
2. Tap **Create link**. This starts uploading new fixes immediately.
   Tap **Send or stop** and **Send link** to open the Android share sheet.
   Anyone with the link can follow, including people it gets forwarded to.
3. Tap **Send or stop** and **Stop sharing** on details or under **Sessions**.
   Recording continues. Ending or splitting a recording also stops live
   sharing. If offline, deletion is retried and the live link expires after
   two minutes without updates. The next recording starts private.

In **Sessions**, tap **Link** beside a recording with GPS to share
the entire route for one hour, including its start and end. Saved links
share coordinates only. The file export button still exports the recording.
Only one link can be active on the phone. Stop it before creating another.
The viewer clears the address fragment on opening, so reopen the original
link to reload. Street tiles are optional and disclose the viewed area
and viewer IP to OpenStreetMap.

For a local debug build, run the [smoke test server](../web/NIXOS.md#local-smoke-test)
and `adb reverse tcp:8787 tcp:8787`. Use `http://127.0.0.1:8787` in
the emulator with the test key. Inject simulated positions with e.g.
`adb emu geo fix 121.001 25.001 45`. Open the link on the host browser.
Loopback links only work locally. Release builds require HTTPS.

## Publishing an APK

The [Info tab](../README.md#android-updates) links directly to the APKs.
Each push to main runs the same tests and signing steps as a tagged release.
A successful main build updates the reserved `main-build` tag and prerelease,
leaving the stable download unchanged. Both channels keep the same Android
version code so you can switch back to stable.

Pushing any other new tag to GitHub runs the release unit tests, builds and signs
`blading-tag.apk`, then publishes it on a GitHub Release with generated notes.
The tag names the release. The app version still comes from `app/build.gradle.kts`.

For stable phone installs, add https://github.com/JohnAZoidberg/blading-tag
to Obtainium and exclude prereleases. Install through Obtainium and follow its
update prompts. The rolling main-build tag is replaced in place, so use the
Info tab for experimental downloads. Back up sessions before switching from
a differently signed debug install. See the root README for migration details.

Blading Tag and DianDu share one signing key. Each repository has independent
Actions secrets. Treat access to either release workflow as access to both
apps' signing identity. Keep the keystore and password backed up securely.

The repository already has signing secrets configured. To restore them, use
the original local `~/blading-tag.p12` or its secure backup and the two
`gh secret set` commands below from this repository. Skip key generation.
Never paste the password into chat or commit the keystore.

For a new app only, before the first tag, configure two repository Actions secrets. Use a
single-key PKCS12 keystore with the same password for the key and store.
Keep a secure backup of both so future APKs can update existing installs.
If you already distribute signed builds, reuse the original signing key.

To create a new key and set the secrets from the repository with GitHub CLI
(on Linux), run the following. Enter the same password at both prompts.

```bash
keytool -genkeypair -storetype PKCS12 -keystore ~/blading-tag.p12 \
  -alias blading-tag -keyalg RSA -keysize 3072 -validity 10000
base64 -w0 ~/blading-tag.p12 | gh secret set ANDROID_KEYSTORE_BASE64
gh secret set ANDROID_KEYSTORE_PASSWORD
```

Only allow trusted contributors to push tags or modify release workflows.
For example, after pushing the workflow, run `git tag v0.1.0` and
`git push <remote> v0.1.0` to publish that version.
