# Nothing Media Sheet

Companion Vector / LSPosed module for Nothing OS 5 that opens a frosted-glass expanded media player sheet when you tap the Quick Settings or shade media card.

## Features

- Opens a floating expanded media player sheet on tapping the Quick Settings / shade media widget (`CompactCardForeground` and `CardForegroundContent`), with container-morph enter and exit animations.
- Animated 3-color AGSL mesh glass background (`LIVING_GLASS_AGSL`) tinted by the current album cover, plus hardware backdrop blur and dim.
- Interactive dotless seekbar with timestamps, 5-slot transport controls (previous, play/pause, next, and up to two custom session actions), live music volume slider with step buttons, and an output-device switcher pill.
- Tap the artwork header to open the media app, swipe down or tap outside to dismiss, and auto-dismiss when the screen turns off or locks.

## Installation

1. Download and install `NothingMediaSheet-1.0.7.apk` from [GitHub Releases](https://github.com/ShinysLove/NothingGlass/releases/latest).
2. In Vector or LSPosed, enable **Nothing Media Sheet** (`io.github.nothingmediasheet`) and select **System UI** (`com.android.systemui`).
3. Reboot your phone.

## Build from source

Install **JDK 17 or newer**, **Android SDK Platform 37.0**, and **Android SDK Build Tools 36.0.0**.

On Windows PowerShell:

```powershell
./build.ps1
```

On Linux or macOS, set `ANDROID_HOME` to your Android SDK path, install `zip`, and run:

```sh
./build.sh
```

Both scripts produce `bin/NothingMediaSheet.apk`.
