# Nothing Glass

Nothing Glass is a Vector / LSPosed module for Nothing OS 5. Version 2.0 was a complete rewrite based on NothingBlurShortcuts. Version 2.1 extends the glass effects to the unified shade, where notifications and Quick Settings share the same swipe gesture.

[Download the latest APKs](https://github.com/ShinysLove/NothingGlass/releases/latest)

## Features

- Hardware background blur in the unified and separate shade layouts, with translucent backgrounds at full expansion.
- Frosted notification cards, including grouped notifications, and translucent Quick Settings tiles.
- A soft blur along the moving lower edge of the separate Quick Settings panel. Tiles become sharp as they clear the edge and soften as the panel closes.
- A soft upper edge for scrolling content in the separate Quick Settings and notification panels, plus smoother wallpaper dimming as the panels open.
- Translucent, outlined Bluetooth and compact media cards in Quick Settings. During playback, colors from the album cover spread across the compact player and retract on pause.
- Frosted footer controls in the unified Quick Settings layout. The unified layout uses its native panel transitions.
- Matching glass surfaces for notification history, notification settings, Clear all, the Quick Settings edit button, and the active-apps chip.
- In the separate Quick Settings toolbar, the compact VPN indicator shows the key by itself. The expanded indicator has a translucent pill and a scrolling label with softly faded edges.
- Frosted lock-screen shortcuts and notifications, heads-up alerts, and volume controls inherited from NothingBlurShortcuts.

## Nothing Media Sheet (Companion Module)

This repository also includes [Nothing Media Sheet](NothingMediaSheet/README.md) (`NothingMediaSheet/`, package `io.github.nothingmediasheet`), an optional companion Vector / LSPosed module for Nothing OS 5:

- Tapping the Quick Settings / shade media card opens a floating frosted-glass expanded media player sheet with container-morph transitions and an animated 3-color AGSL artwork mesh background.
- Includes a dotless reactive seekbar, 5-slot transport controls (prev, play/pause, next, and custom session actions), live music volume bar, and an audio output switcher pill.
- Supports tapping the artwork header to open the active player app, swiping down or tapping outside to dismiss, and auto-dismissing on screen off.

## Compatibility

The module targets **Nothing OS 5.0 (Android 17)**. The separate layout was tested on the **Nothing Phone (3a), A059 / Asteroids**, with firmware build **2611061007**. The unified layout hooks were checked against SystemUI from that build. On-device testing of the unified layout is pending.

You need root, a compatible Zygisk implementation, and Vector or an LSPosed build with Android 17 support. The panel effects use Android's cross-window blur support.

## Installation

1. Download and install the Nothing Glass APK (and optionally `NothingMediaSheet-1.0.7.apk`) from GitHub Releases.
2. In Vector or LSPosed, enable **Nothing Glass** (and **Nothing Media Sheet** if installed) and select **System UI** (`com.android.systemui`).
3. Disable Nothing Glass 1.x, NothingBlurShortcuts, or any other module that applies conflicting SystemUI blur effects.
4. Reboot your phone.

Version 2.x uses the package `io.github.nothingblurpanels`. It installs alongside Nothing Glass 1.x and updates compatible Nothing Glass 2.x or Nothing Blur Panels builds signed with the same key. The release APK is debug-signed. Local builds use a locally generated signing key, so their signatures can differ from the release.

To roll back, disable the module in Vector or LSPosed and reboot.

## Build from source

Install **JDK 17 or newer**, **Android SDK Platform 37.0**, and **Android SDK Build Tools 36.0.0**.

On Windows PowerShell:

```powershell
./build.ps1
# Optional companion module:
./NothingMediaSheet/build.ps1
```

On Linux or macOS, set `ANDROID_HOME` to your Android SDK path, install `zip`, and run:

```sh
./build.sh
# Optional companion module:
./NothingMediaSheet/build.sh
```

Both scripts produce `bin/NothingGlass.apk` (and `NothingMediaSheet/bin/NothingMediaSheet.apk` for the companion module). Build output and the local signing key are kept out of Git.

## Credits

- **Ak1o-T** created [NothingBlurShortcuts](https://github.com/Ak1o-T/NothingBlurShortcuts), the open-source project that provides the foundation for this rewrite, including the lock-screen, heads-up notification, and volume rendering.
- **ShinysLove** maintains Nothing Glass and developed the split-shade integration and control styling.

The 2.x source is licensed under the [Apache License 2.0](LICENSE). The historical Nothing Glass 1.x source retains its [MIT license](LICENSE-LEGACY).
