# DeX Monitor 0.9.3

Floating performance strip and desktop-style monitoring window for Samsung DeX.

## Current features
- Floating strip prefers an active external DeX display and falls back to the phone display when no external display is available.
- Retries overlay attachment if Android has detected a display but the display window is not ready yet.
- Recreates the overlay after display/screen state changes.
- Drag position is saved in density-independent units so it is more consistent across display density changes.
- Tap the strip to expand details; the detail panel collapses automatically after 10 seconds.
- Compact mode samples at a lower frequency than expanded mode.
- CPU utilization is read from system counters when available; it is not fabricated from CPU clock speed.
- RAM, battery, network, temperature, CPU/GPU clocks and app usage are shown where Android/kernel access permits. Unsupported values may show N/A.
- A separate resizable monitoring activity is available for DeX.
- Optional accessibility keyboard shortcuts and a Quick Settings tile are supported where configured.

## Build
GitHub Actions builds a debug APK on pushes to `main`, `master`, and `redesign`.

1. Open the repository's Actions tab.
2. Select the latest successful **Build APK** run.
3. Download the `DeXMonitor-debug-apk` artifact and extract `app-debug.apk`.
4. Install the APK on the Android device.

The workflow uses Java 17 and Gradle 8.5. The repository does not currently include a Gradle wrapper.

## Setup and use
1. Install and open DeX Monitor.
2. Grant the **Appear on top** permission.
3. Tap **Bật / áp dụng thanh DeX Monitor**.
4. Connect to the DeX display. The overlay attempts to use the external display first.
5. Tap the strip to expand details and drag it to reposition.
6. Use **Đặt lại vị trí thanh** if the saved position is inconvenient.

Usage Access is optional and enables foreground-usage summaries. Accessibility permission is optional and is required only for keyboard shortcuts.

## Known limitations
- A debug build is not a substitute for testing on the target Samsung device and One UI version.
- Android may restrict CPU, GPU, thermal and per-app process data. Unsupported metrics are displayed as N/A.
- App usage represents foreground time over the last 24 hours; it is not a live process list or per-app RAM report.
- The floating strip is a separate overlay and cannot be embedded into Samsung's native DeX taskbar.
- Actual display reconnect, scaling and positioning behavior must be verified on physical DeX hardware.

## Project status
Version 0.9.3. The current development work is on the `redesign` branch; do not merge it into `main` until the APK is built and tested on the target device.
