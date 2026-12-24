- Commit as you go, if there are changes you didn't make, don't commit those. Use git to selectively stage the changes you made
- For the Android app
  - Test changes. Usually I have a phone with ADB connected, if not ask me. I may or may not have a tag or HRM available
- For firmware and android app
  - The readme describes some end-user behavior like button, if you make change related to those, update it

## Android releases and testing

- Prefer an emulator for routine Android tests. Use a physical device for BLE,
  sensors or other hardware checks when needed. Keep the daily phone install
  on signed GitHub builds. Check the application ID and signer before any
  local install and never uninstall to resolve a signature mismatch without approval.
- Follow android/README.md under “Publishing an APK”. Preserve the existing
  signing identity (local keystore ~/blading-tag.p12). Never print, commit or
  regenerate signing secrets. A push to main publishes a rolling prerelease.
  Only push or tag when requested.
