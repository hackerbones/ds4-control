# DS4 Control Center

Test, tune and light up a PS4 DualShock 4 controller — on a computer, in a phone browser, or as an Android app.

| Where | What works |
|---|---|
| Chrome / Edge on a computer (`index.html`) | Everything: lightbar colour and effects, speaker / headset / mic volume, rumble, battery, touchpad, live input, drift / range / sensitivity checks |
| Android app (`DS4-Control.apk`) | Live input, button test, drift / range / sensitivity checks, rumble, battery and lightbar (lightbar and battery need Android 12+ and a phone that exposes controller lights) |
| Any phone browser | Live input, button test, drift / range / sensitivity checks, rumble where the browser supports it |

## Android app

Every push to `main` builds the APK on GitHub Actions and publishes it under **Releases → latest-apk**.

1. Pair the controller: Settings → Bluetooth, hold **Share + PS** until the light flashes.
2. Download `DS4-Control.apk` from the latest release, open it and allow installing.
3. Open **DS4 Control** and press any button on the controller.

Android resets the lightbar to its own colour when the app is closed, so leave the app running in the background to keep your colour.
Android doesn't let apps change the controller's speaker or headset volume; use the computer version for that.

## Layout

- `index.html` — the whole interface (one file, no libraries). The Android build copies it into the app.
- `android/` — a small Java WebView wrapper that adds the controller's lights, motors, battery and input through Android's own APIs.
- `.github/workflows/android.yml` — builds and publishes the APK.
