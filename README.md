# DS4 Control Center

Test, tune and light up PS4 (DualShock 4) and PS5 (DualSense) controllers — on a computer, in a phone browser, or as an Android app.

Also: stick calibration (temporary until saved), controller info and genuine check, PS5 haptics (experimental), custom rumble and trigger patterns, share codes, a second controller, start with Windows, low-battery alerts, and keeping the lightbar colour on Android after closing the app. Calibration and controller-info commands are ported from dualshock-tools (MIT).

PS5 extras (full mode: Windows app, or Chrome/Edge on a computer): adaptive triggers (resistance, weapon click, bow, vibration), player lights, mic mute button and its light. DualSense output follows the Linux kernel's hid-playstation driver; trigger effects follow Nielk1's DualSense TriggerEffectGenerator (MIT).

| Where | What works |
|---|---|
| Windows app, or Chrome / Edge on a computer | Everything: lightbar colour and effects, speaker / headset / mic volume, rumble, battery, touchpad, live input, drift / range / sensitivity checks |
| Android app (`DS4-Control.apk`) | Live input, button test, drift / range / sensitivity checks, rumble, battery and lightbar (lightbar and battery need Android 12+ and a phone that exposes controller lights) |
| Any phone browser | Live input, button test, drift / range / sensitivity checks, rumble where the browser supports it |

## Download

- **Windows:** [DS4-Control-Setup.exe](https://github.com/hackerbones/ds4-control/releases/download/latest-pc/DS4-Control-Setup.exe) (installs with Start menu and desktop shortcuts) or [DS4-Control-Portable.exe](https://github.com/hackerbones/ds4-control/releases/download/latest-pc/DS4-Control-Portable.exe) (no install). Not code-signed, so Windows may warn: choose **More info → Run anyway**.
- **Android:** [DS4-Control.apk](https://github.com/hackerbones/ds4-control/releases/download/latest-apk/DS4-Control.apk)
- **Web:** https://hackerbones.github.io/ds4-control/ (Chrome or Edge on a computer for full mode; can be installed from the address bar)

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
- `desktop/` — the Windows app (Electron), which picks the controller automatically and reconnects on launch.
- `.github/workflows/` — build the APK and the Windows app into Releases, and publish the website to GitHub Pages.
