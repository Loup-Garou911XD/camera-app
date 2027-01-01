# Working in this repository

An offline, private-by-default Android camera in Kotlin, Compose and Camera2. GPL-3.0-or-later.

## Commands

Gradle needs JDK 21. On the owner's computer, prefix commands with `env JAVA_HOME=/usr/lib/jvm/java-21-openjdk`; `LOCAL_BUILD.md` lists the local SDK and emulator.

```sh
./gradlew assembleDebug                       # app/build/outputs/apk/debug/app-debug.apk
./gradlew lintDebug testDebugUnitTest         # lint and JVM tests
./gradlew connectedDebugAndroidTest           # device tests, on every connected device
./gradlew assembleDebug assembleDebugAndroidTest lintDebug testDebugUnitTest :app:processReleaseMainManifest   # what CI builds

# One JVM test class or test
./gradlew :feature:capture:testDebugUnitTest --tests '*ProModeTest'
./gradlew :feature:capture:testDebugUnitTest --tests '*ProModeTest.raw is asked for only in pro'

# One device test class, or one test with #name
ANDROID_SERIAL=emulator-5554 ./gradlew :core:camera:connectedDebugAndroidTest --rerun \
  -Pandroid.testInstrumentationRunnerArguments.class=io.github.loupgarou911xd.camera.core.camera.Camera2EngineTest#zoomReachesThePhoto
```

Device tests run on real phones too unless `ANDROID_SERIAL` selects the emulator. Start the emulator with these options; other headless graphics modes break the HEIC test:

```sh
~/android-build/sdk/emulator/emulator -avd camera-test -no-window -gpu swiftshader_indirect -no-audio -no-boot-anim -no-snapshot -camera-back emulated -camera-front emulated
```

- Force-stop `io.github.loupgarou911xd.camera.debug` before device tests. If it holds the camera, the engine tests fail with `IN_USE`.
- Layouts must also work on a small screen: repeat the `:app` and `:feature:capture` device tests with `adb shell 'wm size 320x640; wm density 160'`, then `wm size reset; wm density reset`.
- A few tests are skipped unless asked for by argument, such as `ContinuousCaptureTest#measureGaps` with `gapSeconds`. Lock screen tests set a PIN and run only on the emulator.
- The emulated cameras can show our own generated pictures, and heat, battery and the headset button can be faked. `docs/devices/emulator.md` has the recipes, and `scripts/emulator-scene.py` draws a test panorama and tilts the phone in it. `scripts/emulator-feed.py` plays our own films through the camera, and `scripts/emulator-light.py` changes light and moves something in front of the camera with manual exposure. `scripts/scenes/` shows real places with noise to that camera and measures HDR, night and panorama photos of them. `PanoramaOnCameraTest` makes up the motion and the photos of a turn. Use these before asking for a test on a real phone.

CI (`.github/workflows/ci.yml`) runs on every push and cancels an earlier run on the same branch. The repository is private, so its minutes count.

## Rules

- No CameraX, no proprietary dependencies, and no `INTERNET` permission. `scripts/check-manifest.sh` fails the build if the merged release manifest has it.
- Versions belong only in `gradle/libs.versions.toml`.
- Every source file starts with `// SPDX-License-Identifier: GPL-3.0-or-later`.
- Logs never contain file names, locations or scan results.
- Every control has a label, a 48 dp target and a non-gesture alternative, and must stay usable with the largest text and in both landscapes. UI text lives in string resources.
- No em dashes in code, comments, docs or commit messages, and no tool or assistant attribution in commits.
- The application ID `io.github.loupgarou911xd.camera` is provisional and set only in `app/build.gradle.kts`.

## Architecture

`feature:*` modules depend on `core:*` modules and never on each other. `core:camera` and `core:media` do not know each other either; `feature:capture` connects them, and `app` wires everything with Hilt in `AppModule`. `core:settings` holds `AppSettings` and the types that others share.

**Camera engine (`core:camera`).** `CameraEngine` is the only way to a camera, and `Camera2Engine` its only real implementation. All its state lives on one camera thread, and a mutex serialises opening and closing.
- `open` takes an `owner`, because Android starts a new screen before it stops the old one. A late `close` from the old owner must not shut the new one's camera.
- `StreamPlanner.plans` lists output combinations from best to simplest, and the engine tries them in order. `liveFrames` tells whether the analysis stream survived.
- `StillCapture` pairs photo and RAW images with their capture result by timestamp. Images outlive the session until they are released, since they may still be saving. At most two RAW pictures are open at once.
- `settle` lets focus and exposure come to rest before shots that must all be alike, and a tapped point is held across a restart with the same lens.
- `captureContinuously` pauses the preview and queues exposures ahead, so that star trails have no visible gaps.
- Decisions are plain Kotlin without Android and tested on the JVM: stream plans, lens choice, exposure steps, white balance, capture sequence. Quirks of single phones go into `QuirkRegistry`.
- `beforeStep` lets device tests make a step fail. `FakeCameraEngine` and `testLens` in `testFixtures` stand in for the camera everywhere else.

**Saving (`core:media`).** A `PhotoJob` goes through `QueuedPhotoSaver`, which runs in an app-wide scope so that leaving the screen cannot lose a photo: encode or keep the JPEG, clean it, then write to `MediaStorage` as a pending file that is published only when complete.
- With `PrivacyLevel.PRIVATE`, `JpegSanitizer`, `Mp4Sanitizer` and `DngSanitizer` remove details, and names are random. If cleaning fails, nothing is saved silently: `SaveResult.StripFailed` makes the user decide.
- RAW and photo are saved as two files with one name. `SaveResult.Saved.missing` names a half that was lost.

**Merging (`core:imaging`).** Plain Kotlin without Android, so it is tested on the JVM with drawn scenes (`Scenes` and `Room` in `testFixtures`). `Aligner` finds how each shot moved, `Merger` averages what fits the base shot and leaves out what moved, and a `Finish` undoes the camera's curve and brightens: `Brightness` everything alike for night, `AreaBrightness` with a `LightMap` only the dark areas for HDR. Memory is tight: pictures have at most 16 megapixels, buffers are reused, and no more than four shots are open at once. `Panorama` joins the photos of a turn on a `Cylinder`: motion data says roughly where each one belongs, the picture says exactly, and `SeamFinder` finds the cut where the two differ least.

**Capture screen (`feature:capture`).** `CaptureViewModel` exposes one immutable `CaptureUiState`, and `CaptureContent` draws any state without a camera, which is how the screen tests work.
- Pro dial, live aids, series and merged photos are separate parts, each with its own controller, actions, composables and strings file. They reach the rest only through `ShotContext`; test them alone with `FakeShotContext`.
- `MergeController` takes night and HDR photos in Photo mode, planned by `NightPlanner` and `HdrPlanner`. Both need a session opened with `forMerging`, so the camera restarts when one of them begins or ends, but not between them. `ContrastWatch` decides when Auto takes HDR. The shots are merged while they arrive, and `PhotoSource.Made` finishes the picture only when the saver asks for it.
- For Night lying still, `Majority` lets most shots decide for each block instead of the base, so passers-by vanish. `Rivals` keeps the blocks' second groups, for at most a quarter of the picture. In the hand, for HDR, and without memory the base decides.
- `PanoramaController` takes a panorama. It holds exposure, focus and white balance from the press to the end, `TurnGuide` decides from the motion sensors when a photo is due and what to tell the user, and the photos are joined while they arrive. Only two may be in memory, so slow joining delays the next photo.
- `CameraReadings.lamps` says whether the camera sees lamps that pulse with the mains. Every planner then passes its shutter time through `Lamps.longestWithin`, so that it lasts whole pulses and leaves no bands where that is possible: less than one pulse stays as it is.
- The engine has room for one analyzer. On this screen `LiveFrames` owns it and shares the frames. Frames wanted only by HDR are optional: they never cost the photo anything.
- Once a photo is being taken it runs under `NonCancellable`. While `isOccupied` is true, nothing may restart the camera.
- In reverse landscape, `LocalHalfTurn` mirrors the layout so that each control stays at the same place on the phone. Use `turningRow` and `turningColumn` for new rows and columns.

**Entry points (`app`).** `MainActivity` is the normal app. `SecureCaptureActivity` runs over the lock screen, shows only shots of that session, and asks for an unlock before anything that reveals or weakens privacy (see `LockedActions`). `ExternalCaptureActivity` takes a photo or clip for another app, keeps it in the cache until the user accepts it, and refuses to write to this app's own files.

## Documents

- `docs/superpowers/specs` holds the approved designs, which are the authority on behaviour, and `docs/superpowers/plans` the plans made from them.
- `docs/testing/release-checklist.md` lists what must be checked by hand, and `docs/devices` what was found on real devices.
