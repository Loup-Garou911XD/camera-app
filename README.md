# Camera

A free camera app for Android 10 and newer. It has no ads or trackers, and it cannot connect to the internet.

The name and app ID are provisional.

## Features

- **Photos** in JPEG, HEIC, WebP or PNG, with flash, timer, zoom, tap to focus and brightness.
- **Night photos** merged from 6 to 15 shots, so that dark scenes show less noise. Automatic in the dark, or always, or never.
- **HDR photos** merged from 4 to 8 darker shots, so that a room and its sunny window both keep their detail. Automatic in strong contrast, or always, or never.
- **Panoramas** of up to 180 degrees, upright or sideways, to the left or right. They are joined on the phone while you turn.
- **Video** up to 4K in H.264 or HEVC, with pause and stabilisation, where the phone supports them.
- **Scanning** of QR codes and barcodes on the phone. Nothing opens until you tap it, and links show their full address first.
- **Lock screen camera** that shows only what was taken since it opened. Settings and older photos need an unlock.
- **Two privacy levels** for the details saved with photos and videos.
- **Pro mode** with manual ISO, shutter, focus and white balance, on lenses that allow it.
- **RAW** as DNG files, alone or together with a photo.
- **Series**: exposure bracketing, focus bracketing, and star trails from many long exposures.
- **Screen aids**: histogram, focus peaking, zebra, thirds grid and level, all off by default.
- **Auto-level** straightens photos taken at a slight angle, if you turn it on.
- The button on a wired headset and the volume keys work as a shutter.

## Privacy

- The app does not ask for internet access. Every check on GitHub fails if that permission appears.
- **Private** removes camera, time and location details, and gives files random names.
- **Standard** keeps camera settings and time. Location is added only if you turn it on.

What it cannot do:

- The save folder and Android's own records still show when a file was made.
- What is in the picture can still identify a person or place.
- RAW files need details about the sensor to open properly, and these can reveal which phone model took them, even with Private.
- Other apps with access to your photos can read them once they are saved.

## Known limits

- Phone makers can hide lenses from other apps. The app can only offer the lenses that Android shows it.
- Since Android 11, other apps offer only the preinstalled camera when they need a photo or video, unless they ask for this app by name.
- Each lens sets its own longest shutter time. Star trails go beyond it by combining many shots.
- Night photos need a lens with manual control. The shots take up to 6 seconds in the hand and 10 seconds lying still. What moves meanwhile keeps the noise of a single shot. Lying still, somebody who walks through usually vanishes, unless they stay for most of the shots or fill a large part of the picture.
- HDR photos need such a lens too. Automatic HDR also needs live pictures next to the photo; without them, HDR can still be chosen by hand.
- Panoramas need a lens that can hold its exposure, and motion sensors. Turn slowly and around the phone, not around yourself: close things can break at the joins, and a turn that is too fast ends early. Somebody who crosses it appears once or not at all. Somebody who walks along with it can appear more than once, and in front of a plain wall or sky can end it early or make it a few degrees too narrow.
- Live aids need an extra picture stream. A camera that refuses it next to RAW and a photo shows no aids for that combination, and the app says why.
- RAW files always show the whole picture, without zoom, and are never straightened.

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
