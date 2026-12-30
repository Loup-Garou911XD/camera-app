# Camera

A free camera app for Android 10 and newer. It has no ads or trackers, and it cannot connect to the internet.

The name and app ID are provisional.

## Features

- **Photos** in JPEG, HEIC, WebP or PNG, with flash, timer, zoom, tap to focus and brightness.
- **Video** up to 4K in H.264 or HEVC, with pause and stabilisation, where the phone supports them.
- **Scanning** of QR codes and barcodes on the phone. Nothing opens until you tap it, and links show their full address first.
- **Lock screen camera** that shows only what was taken since it opened. Settings and older photos need an unlock.
- **Two privacy levels** for the details saved with photos and videos.
- **Screen aids**: thirds grid and level, both off by default.

## Privacy

- The app does not ask for internet access. Every check on GitHub fails if that permission appears.
- **Private** removes camera, time and location details, and gives files random names.
- **Standard** keeps camera settings and time. Location is added only if you turn it on.

What it cannot do:

- The save folder and Android's own records still show when a file was made.
- What is in the picture can still identify a person or place.
- Other apps with access to your photos can read them once they are saved.

## Known limits

- Phone makers can hide lenses from other apps. The app can only offer the lenses that Android shows it.
- Since Android 11, other apps offer only the preinstalled camera when they need a photo or video, unless they ask for this app by name.
- RAW photos and manual controls are not available yet.

## Build

You need JDK 21 and the Android SDK, with `ANDROID_HOME` set or `sdk.dir` in `local.properties`.

```sh
./gradlew assembleDebug              # app/build/outputs/apk/debug/app-debug.apk
./gradlew lintDebug testDebugUnitTest
./gradlew connectedDebugAndroidTest  # needs an emulator
```

The lock screen tests set a temporary PIN, so they skip real phones.
Before a release, also go through [the checklist](docs/testing/release-checklist.md).

## Licence

GPL-3.0-or-later. See [LICENSE](LICENSE).
