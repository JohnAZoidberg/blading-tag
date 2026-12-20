# Temporary session sharing

See [NixOS setup](NIXOS.md) and [Android controls](../android/README.md#temporary-route-links).
The Android app allows one link at a time so stopping always has a single target.

A skater can invite friends to follow one outing in a browser without
creating accounts. The phone remains the source of the recording. Friends
can open the link late and see the route since sharing began. There is no
public directory, permanent archive or automatic sharing of the next ride.

## What leaves the phone

Sharing starts off for each session, including tag button starts. Show the
selected fields before creating a link. Start with position, speed and altitude. Offer separate opt-ins for heart rate (bpm) and derived
tag metrics such as push rate when available. Avoid raw motion samples,
device addresses, session names and absolute timestamps. A route can still
reveal someone's home and routine.

Build an explicit list of allowed fields on Android before sending anything.
Never upload the session folder or reuse the file export action. Changing
the selection revokes the old link and creates a fresh share. A viewer
may already have saved earlier data.

## Link and server boundaries

- Generate independent 32-byte secrets with a cryptographically secure
  random generator per share. Encode as unpadded base64url. One grants read
  access. Only the phone keeps the secret for updates and deletion.
  Anyone who gets a forwarded viewer link has the same read access.
- Serve a generic viewer at /watch#<secret>. Read the fragment locally,
  clear it from the address bar with replaceState and use an Authorization
  header for same-origin requests. A link preview fetching /watch gets no
  session data. Messaging services may still see the complete link.
- Bundle Leaflet locally as in the Android map. Start with a grid and route
  overlay. External tile requests disclose the viewed area and viewer IP.
  Avoid third-party scripts, analytics and request body or credential logs.
  Use Cache-Control: no-store and Referrer-Policy: no-referrer.
- Bind the prototype to loopback and use adb reverse with a debug build
  and simulated data. Before internet use require HTTPS, restrict creation
  to authorized devices, rate limit requests and cap memory per share and
  across all shares. Keep payloads out of persistent storage and logs.

## Live lifecycle

RecorderService can enqueue a small snapshot every five seconds on a
bounded background queue. Drop stale updates on network failure so recording
continues independently. The viewer polls the full route every five seconds,
shows the age since receipt and marks positions stale after 15 seconds.
Consider a sequence cursor to reduce bandwidth for longer outings.

Expose Stop sharing on the recording screen and the Sessions list. Keep
control credentials in app-private storage outside exports so the app can
revoke after a restart. Stop sharing also runs when recording ends. Stop
sending immediately and request deletion. On acknowledgement the server
has dropped the route and invalidated both secrets. Late updates cannot
recreate a share. Open viewers clear data on revocation or lease expiry.

If offline, show deletion pending and retry. Expire after two minutes
without a phone update, even if viewers keep polling. Run periodic cleanup
and check expiry on every request. Server restart loses all shares.
Require explicit action to share again after expiry.

## Saved routes

The Link action uploads only coordinates, sampling evenly down to
7,200 points if necessary. The immutable snapshot expires in one hour
and can be revoked from Sessions. Deleting the recording also requests
revocation. The whole route is visible. Trimming sensitive endpoints
before upload remains future work.

Street tiles are off until the viewer selects Show streets. The local
Leaflet 1.9.4 distribution under leaflet/ matches Android's bundled copy
and includes its license. Keep both copies in sync when updating.

## Prototype checks

Use an emulator and a second browser. Inspect outgoing payloads for each
sensor selection. Verify late joins, invalid links, denied viewer writes
and deletes, offline stop, stale display, expiry, server restart and
recording continuity. Confirm stopping sharing leaves the local file intact
and the next recording starts private.
