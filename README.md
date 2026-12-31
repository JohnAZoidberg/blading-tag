# blading-tag

A small sensor on your inline skate that records how you skate, so you can see
your push rate and how efficiently you're skating.

It uses a [Nordic nRF54L15 Tag](https://www.nordicsemi.com/Products/Development-hardware/nRF54L15-Tag):
a coin-cell board about the size of a coin, with a motion sensor
(accelerometer + gyroscope) and Bluetooth. You strap the tag to your skate and
skate with your Android phone in your pocket. The phone records the tag's data
together with GPS, and you look at the results afterwards.

> **Status: early.** The firmware streams the motion data over Bluetooth,
> updates over Bluetooth, and goes to sleep when it's not used. The laptop
> recorder and the Android app both record from a real tag, so far on walks
> with the tag on the ankle. The analysis runs on those recordings, but there
> hasn't been a real skate session yet to tune it on. See [PLAN.md](PLAN.md)
> for details and progress.

## What it will do

- **Push rate:** strokes per minute, over the whole session and per km.
- **Efficiency:** distance per push, how much of each stroke is glide vs. push,
  and how your speed relates to your push rate.
- **Fatigue:** how your pushes change from the start of a long skate to the
  end.
- **With a second tag (one per foot):** left vs. right balance.
- **Later:** technique, such as edge angle and push direction.

The tag only records when the app tells it to. When it's not in use it sleeps,
draws almost nothing, and wakes up when the skate moves. One CR2032 coin cell
should last for many sessions.

## How to use it

1. **Mount the tag** firmly on the skate: on the frame, or strapped to the
   cuff. Mount it the same way every time.
2. **Open the app** and press start. The tag wakes up when you move the skate,
   and the app connects and starts recording.
3. **Stand still for 2 seconds**, then skate. Keep the phone with you.
4. **Press stop** when you're done. The session is saved on the phone.

Or, with the phone already in your pocket: tick the tags in the app and tap
**Standby** before you put it away. Then a short press of the tag's button
starts recording on the tag *and* the phone (with GPS). To stop both, hold
the button for two seconds until it flashes red, then release. The tag blinks blue a few seconds after the press once the phone
has joined; if it shows yellow blips instead, the phone hasn't. See
[android/README.md](android/README.md#using-it).
5. **Look at the results:** open **Sessions** and tap **View**. Scroll through
   the stats, pinch the timeline to zoom, and drag it to move through time.
   The timeline overlays heart rate, speed, cadence, and elevation when available.
   On repeated Walking or Skating circuits with GPS, [automatic laps](android/README.md#automatic-laps)
   appear in Stats and on a live swipe page after two complete laps.
   Use the checkboxes below the timeline to hide or show each metric and its scale.
   Sessions with GPS fixes also have a **Map** tab for the recorded route.
   The street map uses OpenStreetMap tiles when available. The route remains
   visible as a grid when the street map is unavailable.
   For analysis on a laptop, share the session or copy it over adb with
   `make -C android pull`, then use the tools in `host/`.

To record wheel speed or crank cadence from a Bluetooth sensor such as the
Magene S314, see [Android sensor setup](android/README.md#cycling-speed-and-cadence).

For a cycling recording with GPS and an HRM, run
`bladetag cycling-report SESSION -o sessions/cycling.html` in the host
environment, then open the page locally. See the
[cycling report instructions](host/README.md#cycling-ride-report).
For a 3D pedal-loop replay, use `bladetag cycling3d SESSION -o sessions/cycling3d.html`.
For a route on a map with an elevation profile and climbs (GPS and HR only,
several rides per page), use `bladetag ride-map SESSION... -o sessions/rides.html`.

## Android updates

GitHub releases and experimental main builds have a dark green launcher icon.
Local builds have a purple background and a small `>_` above the skate.
The mark also distinguishes local builds when Android themes the icons.

Open **Info** to see the installed build time and Git commit. **Hardware support**
shows whether Android reports Bluetooth LE and GPS hardware, even when
Bluetooth or location is turned off. Download the
[latest release](https://github.com/JohnAZoidberg/blading-tag/releases/latest/download/blading-tag.apk)
or the experimental [main build](https://github.com/JohnAZoidberg/blading-tag/releases/download/main-build/blading-tag.apk).
Open the downloaded APK to confirm installation. Both GitHub builds share a
signing key. If switching from a local debug build, export your sessions
before uninstalling it, since uninstalling removes app data.

## The button

The firmware uses one button on the tag (`sw0`). The board file lists a
second one, but it's disabled there and the firmware doesn't use it.

| Do this | What happens | LED |
|---|---|---|
| **Short press** while not recording | Starts recording with the default settings (200 Hz, ±16 g, ±2000 °/s), no phone needed | Green flash; red flash if it can't start (sensor fault, or still finishing the last recording) |
| **Short press** while recording | Ignored; recording continues | No change |
| **Hold 2 s** while recording, then let go | Stops recording, whether the app or the button started it; the connected app saves the session and stops the other tag too. The tag stays awake | Red flash at 2 s, then red flash on release |
| **Hold 2 s** while not recording, then let go | Goes to sleep (System OFF). Bluetooth turns off | Long red flash at 2 s, then 3 short red blinks |
| **Press** (or move the tag) while asleep | Wakes the tag. It restarts and advertises again. This press doesn't start a recording | Short green flash at startup |

Some details:

- Stop and sleep only happen when you **let go**, after the red flash at 2 s.
  Releasing earlier while recording does nothing. A press spanning a change
  between idle and recording (for example, the phone starting or stopping) is ignored.
- Sleep only starts when you **let go**. A button that's still held down
  would wake the tag right away again.
- Without a phone connected, "recording" only means the tag is sampling into
  a small buffer (14336 samples, the **first** ~72 s at 200 Hz). When it's full,
  newer samples are dropped (and counted). If the app connects, it picks up
  the running recording, gets the buffer, and then streams live. With no
  connection for 5 minutes the tag stops and throws the buffer away. The tag
  has no flash storage for sessions, so the phone is what actually records.
- The tag also goes to sleep **by itself** after 10 minutes without motion,
  recording or a connection, without any LED. Asleep it doesn't advertise,
  so the app won't find it until you move it or press the button.

The other LED patterns: a green blip every 2 s means recording and connected,
a yellow blip every 1 s means recording without a connection (into the
buffer), a red blip every 1 s means the same but the buffer is full and
samples are being lost, and blue blinking means the app asked the tag to
identify itself (the app does that for 2 s when it joins a recording).

## Repo layout

| Folder | What's in it |
|---|---|
| [`firmware/`](firmware/) | Firmware for the tag (Zephyr / nRF Connect SDK) |
| [`android/`](android/) | Android app that records the skate session |
| [`host/`](host/) | Laptop tools: Bluetooth recorder, live plot, analysis |

The parts talk to each other through the Bluetooth protocol and session file
format in [PROTOCOL.md](PROTOCOL.md).

## Building and updating the firmware

You only need podman or docker. The nRF Connect SDK toolchain runs in a
container, so nothing else needs to be installed.

```sh
make build   # build bootloader + app in the container
make ota     # update the tag over Bluetooth from the laptop
```

You can also update from your phone with the **nRF Connect Device Manager**
app, using `dfu_application.zip` from the build. A J-Link (`make flash`) is
only needed to recover a tag that won't boot.

See [`firmware/README.md`](firmware/README.md) for details.

## Local analysis web app

Launch a persistent recording library with uploads, background reports, comparisons
and offline downloads. See [host/WEB.md](host/WEB.md) for setup and usage.

To share live GPS with optional heart rate and cadence, or a saved GPS route, see [Android sharing](android/README.md#temporary-route-links) and the [self-hosted viewer](web/README.md).
