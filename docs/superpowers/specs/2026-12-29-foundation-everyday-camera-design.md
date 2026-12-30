# Foundation and everyday camera: design

Covers steps 1 and 2 of the overall plan. Status: approved 2026-12-29.

## Outcome

An installable Android camera that someone could use as their daily camera: photo, video, QR scanning, and private-by-default files, with no network access. It also lays the Camera2 base that Pro controls, bracketing and RAW merging will build on.

**Decided with the project owner:** Camera2 only, no CameraX; one engine behind an interface; licence GPL-3.0-or-later; the provisional application ID below is fine for now; the test phone is a OnePlus 10R 5G over adb.

**Assumed, please correct:**
- The app is public and aimed at both everyday and advanced users.
- The app name and application ID are not chosen. Code uses the provisional ID `io.github.loupgarou911xd.camera`, defined in one place. It must be final before the first public release, because it cannot change afterwards.

### Not in this spec

Manual exposure and focus, DNG, bracketing, histogram, redaction, C2PA, vendor extensions, frame merging, LUTs, Ultra HDR, motion photos, tablet or foldable layouts, and a full gallery. The engine must not block these, but no code is written for them now.

## Toolchain

| Item | Choice |
|---|---|
| Android | minSdk 29, targetSdk 36 |
| Build | AGP 9.5.3, Gradle 9.x supported by that AGP, Kotlin 2.5.0, JDK 21 toolchain |
| UI | Compose BOM 2026.12.00, Material 3 |
| Other libraries | Hilt 2.61, DataStore 1.3.0, ExifInterface 1.4.2, HeifWriter 1.2.0, zxing-cpp 3.2.2 |

Versions live in one version catalog. No proprietary dependencies, which keeps F-Droid possible. There is no NDK code of our own in this phase.

## Modules

- `app`: activities, navigation, dependency wiring.
- `core:camera`: engine interface, Camera2 implementation, capabilities, quirks, fake engine (test fixture).
- `core:media`: encoding, metadata policy, saving.
- `core:settings`: typed settings over DataStore.
- `core:ui`: theme and shared controls.
- `feature:capture`: viewfinder, photo and video modes.
- `feature:scan`: barcode decoding and result sheet.
- `feature:settings`: searchable settings and device report.

Features depend on core modules, never on each other. `core:camera` and `core:media` do not depend on each other; `feature:capture` connects them. Other planned modules are created when they are needed.

## Camera engine

```kotlin
interface CameraEngine {
    val state: StateFlow<EngineState>   // Closed, Opening, Previewing, Recording, Failed(reason)
    val lenses: StateFlow<List<LensCapabilities>>
    suspend fun open(config: SessionConfig)       // lens, mode, sizes, frame rate, outputs
    fun attachPreview(surface: Surface?)
    fun update(controls: CaptureControls)         // zoom, flash, focus point, exposure compensation
    suspend fun capture(request: StillRequest): CapturedFrame
    suspend fun startRecording(target: RecordingTarget)
    suspend fun pauseRecording()
    suspend fun resumeRecording()
    suspend fun stopRecording(): RecordingResult
    suspend fun close()
}
```

- **One owner.** All Camera2 calls run on one dedicated thread. Commands are serialised, so a quick lens switch cannot overlap an open or close.
- **`open` with a new config** reconfigures the session, and reopens the device only if the lens needs a different camera ID.
- **`CapturedFrame`** carries the image, its format, its `TotalCaptureResult` and the rotation. The caller must close it. Keeping the result with the image is what later makes DNG and merging possible.
- **Still capture** runs autofocus and exposure precapture when flash or focus state requires it, with a timeout so the shutter always fires.
- **Tap to focus** meters at the point, holds for 5 seconds or until the scene changes, then returns to continuous focus.

### Streams

| Mode | Streams |
|---|---|
| Photo | Preview, plus full-size JPEG, or YUV for other formats |
| Scan | Preview, plus YUV up to 1280x720 |
| Video | Preview, plus recorder surface |

These follow the combinations Android guarantees for basic devices. If a session is refused, the engine retries once at a smaller preview size, then reports a failure. Photo capture during video is left out.

### Lenses and zoom

- Lenses come from `CameraManager`. Logical cameras are preferred, since the system then switches physical lenses during zoom.
- Zoom uses `CONTROL_ZOOM_RATIO` on Android 11 and later when supported, and a crop region otherwise.
- Separately exposed rear cameras appear as extra lens buttons, labelled by field of view relative to the main camera (such as 0.6x, 1x, 3x). Duplicates of a range the logical camera covers are hidden.
- Phones that hide lenses from other apps will not show them. This is a system limit.

### Capabilities and quirks

- `LensCapabilities` is a plain data class built once per lens: hardware level, sizes, formats, frame rates, flash, zoom range, stabilisation, manual and RAW support. The UI shows only what it reports.
- `QuirkRegistry` maps manufacturer, model and Android version to named overrides, such as "skip this size". Each entry needs a comment with the symptom and a test. It starts empty.
- **Device report:** settings can export all capabilities, active quirks and recent engine errors as JSON through the share sheet. It holds no serial numbers, accounts, location or file names.

### Failures

- **Camera in use or disconnected:** show a message, retry on return to the app or when the camera becomes available.
- **Camera error:** close, reopen once, then show a retry button.
- **Permission denied:** explain and link to system settings. Without microphone permission, video records silently and says so.
- **Backgrounded while recording:** stop and save the clip.

## Saving

Order: capture, encode, apply metadata policy, save. Later stages (merge, LUT, redact, sign) slot in at the positions the overall plan fixes.

### Formats

- **JPEG** comes straight from the camera, with no re-encoding.
- **HEIC, WebP and PNG** are encoded from YUV, so there is no intermediate JPEG loss. If full-size YUV is unavailable, the app decodes a maximum-quality JPEG instead.
- HEIC is hidden when the device has no suitable encoder. The interface notes that PNG files are large.

### Metadata policy

| | Private (default) | Standard |
|---|---|---|
| Photo EXIF | Orientation only | Camera, exposure and time |
| Location | Never | Only if separately enabled |
| Video | Creation time and Android version cleared | Kept |
| File name | Random ID | Date and time |

- For JPEG, Private rewrites the file at segment level: it drops EXIF, XMP, IPTC, comments and data after the image, and keeps the colour profile. It then adds back a minimal orientation tag. Image data is untouched.
- For video, Private zeroes timestamps in the MP4 headers and blanks the version tag in place.
- If stripping fails, the file is not saved as if it were private. The user sees an error and can choose to save it as is.
- The interface states the limits: the save folder and the system's own "date added" still reveal when a file was made, and image content can identify a person or place.

### Storage

- Default is `DCIM/Camera` through MediaStore, using pending entries so other apps never see partial files. No storage permission is needed.
- A custom folder uses the system folder picker. If access is lost, the app saves to the default folder and says so.
- Photos are written in an app-scoped coroutine so leaving the screen does not cancel a save. At most three wait at once; the shutter then shows busy.
- Low space is checked before recording, and recording stops cleanly when space runs out.

## Video

`MediaRecorder` with the device's supported profiles: up to 4K, 30 or 60 fps, H.264 or HEVC, with stabilisation, pause and torch where supported. It handles encoding and audio sync for us. Tracked redaction in step 4 may need `MediaCodec`; recording sits behind the engine, so that swap stays internal.

## Interface

- **Viewfinder:** preview, shutter, lens buttons, mode strip (Scan, Photo, Video), last shot, and one top row for flash, timer, privacy level and settings.
- **Preview** uses a `SurfaceView` hosted in Compose, for efficiency and correct system rotation.
- **Gestures:** pinch to zoom, tap to focus, drag for exposure, swipe to change mode. Volume keys fire the shutter by default.
- **Overlays:** thirds grid and level, both off by default. Timer is off, 3 or 10 seconds.
- **State:** each screen has a ViewModel exposing one immutable state object.
- **Accessibility from the start:** labels on every control, 48dp targets, non-gesture alternatives, and dynamic colour with sufficient contrast.

### Scan mode

Decoding happens only in Scan mode, on the device. A result opens a sheet showing the full content, with copy, share and open. Nothing opens automatically, and links show their full address first.

### Entry points

- Launcher and the standard "open camera" intents.
- "Take a photo or video for me" intents from other apps, returning to the caller. Photos follow the current privacy level.
  Since Android 11, only a preinstalled camera is offered for these. Other apps reach this one only by
  naming it, or on Android 10.
- **Lock screen:** a separate activity that shows only shots taken in that session. Settings, sharing and older photos need an unlock.
- Unlocked, the last-shot button opens the system's photo viewer.

## Privacy guarantees

- No `INTERNET` permission. CI fails if the merged release manifest contains it.
- Location permission is requested only when the user enables location.
- Backups exclude app data. Logs never contain file names, locations or scan results.

## Testing

- **Unit:** lens deduplication and labels, stream choice, zoom mapping, quirk matching, settings, file naming.
- **Metadata:** sample files packed with EXIF, GPS, XMP, IPTC and trailing data go through Private. An independent reader must find nothing except orientation, and decoded pixels must match exactly for JPEG.
- **ViewModels and UI:** run against the fake engine, including every failure above.
- **Emulator:** open, capture, record, switch lens and rotate, using the virtual camera.
- **Real phones:** a written checklist per release. The emulator cannot prove focus, flash, lens switching or vendor behaviour.
- **CI:** build, lint, unit tests and manifest check in parallel jobs on each push; emulator tests on pull requests.

## Done when

**Step 1**
- A build installs, opens the main camera and shows a correctly oriented preview.
- The device report exports, and CI passes.

**Step 2**
- Every feature above works on the emulator where it can, and on at least one real phone.
- 50 consecutive photos, and 20 rapid lens switches, cause no crash, hang or lost file.
- Private files pass the metadata tests in every format.

## Before implementation

- Install the Android SDK; none was found on this machine.
- Connect the OnePlus 10R 5G with USB debugging on, and record its Android version and camera capabilities.
