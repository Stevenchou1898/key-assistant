# Key Assistant

[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)
[![Android](https://img.shields.io/badge/Android-7.0%2B-brightgreen.svg)](https://www.android.com/)
[![Release](https://img.shields.io/github/v/release/Stevenchou1898/key-assistant.svg)](https://github.com/Stevenchou1898/key-assistant/releases)

A fully offline Android shortcut utility with no ads, analytics, licensing checks, trial limits, or internet permission. It also measures real battery capacity from the fuel gauge and compares it with the system design capacity.

[中文说明](README.md) · [Download APK](https://github.com/Stevenchou1898/key-assistant/releases/latest) · [Usage examples](docs/usage-examples.md)

## Features

- Map volume up and volume down independently to screen-off, power menu, or normal volume behavior.
- Double-tap volume up to toggle the flashlight and volume down to open the camera by default, triggered within 0.35 s; both can be changed or disabled.
- Visible system volume panel and key-press sound for volume shortcuts.
- Six shake-to-wake sensitivity levels, with optional screen-on listening. Shake runs in a standalone foreground service, so it keeps working even if the system turns accessibility off. While the screen is off it also arms the hardware significant-motion trigger, so a shake wakes the CPU even after battery saver has released the wake lock and the CPU is asleep; a wake-lock guard re-acquires a released lock every 60 seconds, and the watchdog restarts the shake service if it is killed.
- Coexists with the system lift-to-wake option (ColorOS, MIUI/HyperOS, EMUI/HarmonyOS, OriginOS, etc.): shake lights the screen when the system does not, and if the system wakes and then quickly sleeps the screen while the phone is moving, the app lights it again (at most twice per episode) and holds it until the normal auto-off time. The persistent notification shows whether the most recent screen-on came from Key Assistant or from the system (lift to wake).
- Pocket-safe shake: while the proximity sensor is covered (pocket/bag), shake movement is ignored so walking no longer wakes the screen, without lowering sensitivity.
- Volume-up wake while the screen is off, with volume down left as the normal system volume; it can coexist with shake, and at least one wake method stays enabled.
- Opt-in incoming-call screen wake that holds the display on for the whole ring, even when the screen was already on and the system would otherwise sleep it; the lock is released when the call is answered, rejected, or missed. During calls volume keys keep their native behavior. Since Android 15 a third-party wake lock can no longer light the panel on some OEM builds, so the panel is turned on through the supported turn-screen-on activity; shaking during a ring also bypasses the pocket gate so the phone can be picked up to see the caller.
- Four persistent-notification shortcuts: screen off, power menu, volume up, and volume down.
- Optional Bluetooth auto-start: when headphones, a speaker or a car stereo connects, the chosen app is opened (Tomato Music by default); if the chosen app is a music player, playback starts or resumes automatically.
- Battery capacity test: computes capacity from the fuel-gauge charge counter, not from the battery percentage, and compares it with the system design capacity to show health. It switches to a span measurement after 5% charge change and reads the full capacity directly at 99–100%; a reboot or counter reset starts a new test.
- Battery saver notice: saving mode suspends the system lift-to-wake and can restrict background waking; the persistent notification and the environment check both point this out and link to the battery settings.
- Environment check checklist for accessibility, notifications, battery optimization, power saving, and autostart (five checks), with one-tap fixes.
- One-tap battery-optimization exemption, with a safe fallback to the exemption list or app details.
- Service health watchdog: if the accessibility service is disabled or stopped, the persistent notification turns into a warning that links directly to re-enable it. A separate fallback alert is posted only when no persistent notification exists.
- Service restoration after boot only when the user has already enabled accessibility.
- Simplified Chinese and English UI, with an in-app Follow system / 简体中文 / English selector.
- Native Java implementation with no third-party runtime SDKs.

## Build

Requirements: JDK 17, Android SDK Platform 35, Build Tools 34.0.0, and the included Gradle 8.10 wrapper.

```bash
./gradlew assembleDebug
./gradlew assembleRelease
```

On Windows, use `gradlew.bat`. Without release-signing environment variables, `assembleRelease` produces an unsigned APK. Install the signed APK from Releases for normal use.

Optional signing variables:

```text
KEY_ASSISTANT_KEYSTORE
KEY_ASSISTANT_STORE_PASSWORD
KEY_ASSISTANT_KEY_ALIAS
KEY_ASSISTANT_KEY_PASSWORD
```

Never commit signing keys or `local.properties`.

## Privacy

The app has no `INTERNET` permission and does not read screen content, contacts, or personal files. Settings are stored only on the device.

Accessibility is used for volume-key events and system shortcuts. Notifications provide service status and quick actions. A wake lock enables shake-to-wake, volume-up wake and incoming-call wake. The Phone permission is requested only when the user enables wake on incoming call and is used only for the ringing/in-call state, never numbers or call content. The Nearby devices (Bluetooth) permission is requested only when Bluetooth auto-play is enabled and is used only for A2DP connection state, never scanning or pairing. Boot and battery permissions support optional reliability behavior.

See the [Chinese README](README.md) for permission details, project structure, compatibility notes, and contribution guidelines.

## License

[MIT](LICENSE), Copyright (c) 2026 Steven Chou.
