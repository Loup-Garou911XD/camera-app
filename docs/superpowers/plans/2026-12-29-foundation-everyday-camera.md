# Foundation and Everyday Camera Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Build an offline Android camera with photo, video and QR scanning whose files are private by default.

**Architecture:** One Camera2 engine sits behind `CameraEngine` and serialises every command on one thread. Decision logic (lens choice, stream choice, metadata stripping) is plain Kotlin tested on the JVM; Android classes stay in thin adapters. Features talk to the engine and the saver, never to each other.

**Tech Stack:** Kotlin, Compose, Material 3, Camera2, MediaRecorder, Hilt, DataStore, HeifWriter, zxing-cpp.

**Spec:** `docs/superpowers/specs/2026-12-29-foundation-everyday-camera-design.md`

## Global Constraints

- minSdk 29, targetSdk 36, JDK 21 toolchain, AGP 9.5.3, Kotlin 2.5.0, a Gradle version that AGP supports.
- Compose BOM 2026.12.00, Hilt 2.61, DataStore 1.3.0, ExifInterface 1.4.2, HeifWriter 1.2.0, zxing-cpp 3.2.2. Versions only in `gradle/libs.versions.toml`.
- Application ID `io.github.loupgarou911xd.camera`, set only in `app/build.gradle.kts`.
- Licence GPL-3.0-or-later. Every source file starts with `// SPDX-License-Identifier: GPL-3.0-or-later`.
- No `INTERNET` permission. No proprietary dependencies. No CameraX.
- Logs never contain file names, locations or scan results.
- Every control has a label, a 48dp target and a non-gesture alternative. UI text lives in string resources.
- No em dashes in code, comments, docs or commit messages. No tool or assistant attribution in commits.
- Work on branch `foundation-everyday-camera` and push it for CI. Do not merge to `main` without being asked.
- Device tests touch only files the test created.
- Build and test on GitHub Actions only; install nothing locally. CI uploads app and device-test APKs, which run on the phone through the existing adb.
- One CI build job, not several, to save Actions minutes on this private repository.

## Review Focus

1. Shutter pressed during a lens switch or while the camera opens: ignored cleanly, no crash (Task 9).
2. A call takes the microphone, or the camera disconnects, while recording: the clip so far is kept (Task 10).
3. The app is killed mid-save: no broken file appears in the gallery, and leftovers are cleaned up (Task 7).
4. A truncated or odd JPEG reaches the stripper: a clear failure, never a file wrongly called private (Task 6).
5. A QR code holds a huge payload, control characters or a non-web scheme: shown safely, never opened automatically (Task 11).

## File Structure

Package root is `io.github.loupgarou911xd.camera`, shortened to `…` below. Sources live under `src/main/kotlin`, JVM tests under `src/test/kotlin`, device tests under `src/androidTest/kotlin`.

- `core/camera`: `Capabilities.kt`, `LensCatalog.kt`, `StreamPlanner.kt`, `Quirks.kt`, `DeviceReport.kt`, `CameraEngine.kt`, `camera2/` (`Camera2Engine.kt`, `CapabilityReader.kt`, `StillCapture.kt`, `Recorder.kt`), and `FakeCameraEngine.kt` in `src/testFixtures/kotlin`.
- `core/media`: `JpegSanitizer.kt`, `Mp4Sanitizer.kt`, `FileNamer.kt`, `ImageEncoder.kt`, `MediaStorage.kt`, `PhotoSaver.kt`, `VideoSaver.kt`.
- `core/settings`: `MediaTypes.kt`, `AppSettings.kt`, `SettingsRepository.kt`.
- `core/ui`: `Theme.kt`, `Controls.kt`.
- `feature/capture`: `CaptureViewModel.kt`, `CaptureScreen.kt`, `PreviewSurface.kt`, `Overlays.kt`, `Permissions.kt`.
- `feature/scan`: `BarcodeAnalyzer.kt`, `ScanContent.kt`, `ScanSheet.kt`.
- `feature/settings`: `SettingsScreen.kt`, `ReportExporter.kt`.
- `app`: `MainActivity.kt`, `SecureCaptureActivity.kt`, `ExternalCaptureActivity.kt`, `AppModule.kt`.

---

### Task 1: Buildable project and CI

**Files:** Create `settings.gradle.kts`, `build.gradle.kts`, `gradle/libs.versions.toml`, the Gradle wrapper, `.gitignore`, `LICENSE`, `.github/workflows/ci.yml`, `scripts/check-manifest.sh`, one `build.gradle.kts` per module, `app/src/main/AndroidManifest.xml`, `…/MainActivity.kt`. Modify `README.md`.

**Interfaces:** Produces the eight modules `:app`, `:core:camera`, `:core:media`, `:core:settings`, `:core:ui`, `:feature:capture`, `:feature:scan`, `:feature:settings`, and `scripts/check-manifest.sh <merged-manifest>`.

- [ ] **Step 1: Use GitHub Actions as the toolchain.** Nothing is installed locally. Every Gradle command in this plan runs in CI.
- [ ] **Step 2: Record the phone.** Run `adb shell getprop ro.build.version.release` and `adb shell dumpsys media.camera`. Save the model, Android version and a camera summary, without serial numbers, to `docs/devices/oneplus-10r.md`.
- [ ] **Step 3: Create the modules** and a `MainActivity` showing the app name. Disable backup with `android:allowBackup="false"` and data extraction rules that exclude everything.
- [ ] **Step 4: Write `check-manifest.sh`.** It exits 1 if the manifest declares `android.permission.INTERNET`, and 0 otherwise. Prove both outcomes with one temporary manifest of each kind.
- [ ] **Step 5: Write CI:** one job runs `assembleDebug`, `lintDebug`, `testDebugUnitTest`, `:app:processReleaseMainManifest` and the manifest check, then uploads the APKs. Add an API 34 emulator job with the first device test (Task 4).
- [ ] **Step 6: Verify.** `./gradlew assembleDebug lintDebug testDebugUnitTest` passes in CI; the uploaded APK installs with `adb install -r` and opens on the phone.
- [ ] **Step 7: Commit** `build: scaffold modules and CI`.

### Task 2: Lenses, streams, quirks and report

**Files:** Create `Capabilities.kt`, `LensCatalog.kt`, `StreamPlanner.kt`, `Quirks.kt`, `DeviceReport.kt`, and a matching test file for each except `Capabilities.kt`, in `core/camera`, plus `MediaTypes.kt` in `core/settings`.

**Interfaces:** Produces plain Kotlin with no Android imports. `:core:camera` and `:core:media` depend on `:core:settings` for the shared types, and `:core:settings` depends on no other module:

```kotlin
// core/settings/MediaTypes.kt
data class PixelSize(val width: Int, val height: Int)
enum class StillFormat { JPEG, HEIC, WEBP, PNG }
enum class VideoCodec { H264, HEVC }
data class VideoProfile(val size: PixelSize, val fps: Int, val codec: VideoCodec, val bitRate: Int)

// core/camera
data class LensId(val cameraId: String)
enum class Facing { BACK, FRONT, EXTERNAL }
enum class CaptureMode { SCAN, PHOTO, VIDEO }

data class LensCapabilities(
    val id: LensId, val facing: Facing, val hardwareLevel: String,
    val isLogical: Boolean, val physicalIds: Set<String>,
    val focalLengthMm: Float, val sensorWidthMm: Float, val sensorOrientation: Int,
    val jpegSizes: List<PixelSize>, val yuvSizes: List<PixelSize>, val previewSizes: List<PixelSize>,
    val videoProfiles: List<VideoProfile>,
    val hasFlash: Boolean, val zoomMin: Float, val zoomMax: Float, val usesZoomRatio: Boolean,
    val canMeterFocus: Boolean, val canMeterExposure: Boolean,
    val evMin: Int, val evMax: Int, val evStep: Float,
    val videoStabilization: Boolean, val manualSensor: Boolean, val raw: Boolean,
)

data class LensChoice(val lens: LensCapabilities, val zoom: Float, val label: String)
object LensCatalog { fun choices(all: List<LensCapabilities>, facing: Facing): List<LensChoice> }

data class StreamPlan(val preview: PixelSize, val still: PixelSize?, val stillIsYuv: Boolean, val analysis: PixelSize?, val video: PixelSize?)
object StreamPlanner {
    fun plan(lens: LensCapabilities, mode: CaptureMode, format: StillFormat, profile: VideoProfile?, reduced: Boolean = false): StreamPlan
}

data class DeviceInfo(val manufacturer: String, val model: String, val sdk: Int)
sealed interface Quirk { data class ExcludeSize(val size: PixelSize) : Quirk }
class QuirkRegistry(entries: List<QuirkEntry>) {
    fun activeFor(device: DeviceInfo): List<Quirk>
    fun apply(device: DeviceInfo, lens: LensCapabilities): LensCapabilities
}
data class QuirkEntry(val symptom: String, val matches: (DeviceInfo) -> Boolean, val quirk: Quirk)
object DeviceReport { fun toJson(device: DeviceInfo, lenses: List<LensCapabilities>, quirks: List<Quirk>, errors: List<String>): String }
```

- [ ] **Step 1: Write failing `LensCatalogTest`.** The main lens is the first camera ID of that facing. The relative zoom is `(focal/sensorWidth) / (mainFocal/mainSensorWidth)`, rounded to one decimal.
  - `single lens gives one 1x choice`
  - `logical camera with range 0.6 to 10 gives 0.6x and 1x on the same lens`
  - `separate ultrawide gives 0.6x on its own lens`
  - `separate lens inside the logical camera's range is hidden`; a separate macro camera within 0.1 of an existing choice is hidden too
  - `choices are sorted by zoom`, and `no lens for facing gives an empty list`
- [ ] **Step 2: Write failing `StreamPlannerTest`.**
  - Photo uses the largest JPEG size; HEIC, WebP and PNG use the largest YUV size with `stillIsYuv = true`, or the largest JPEG size with `false` when `yuvSizes` is empty.
  - Preview matches the output's aspect ratio within 0.02 and is at most 1920x1080; `reduced = true` caps it at 1280x720.
  - Scan sets `analysis` to at most 1280x720 and no still size. Video sets `video` to the profile size and no still size.
- [ ] **Step 3: Write failing `QuirksTest` and `DeviceReportTest`.** An excluded size disappears from all size lists for matching devices only. The production registry is empty. Report JSON parses, contains every lens ID, and has exactly the top-level keys `device`, `lenses`, `quirks`, `errors`.
- [ ] **Step 4: Run** `./gradlew :core:camera:testDebugUnitTest`. Expected: compilation failure on missing types.
- [ ] **Step 5: Implement the interfaces above,** then rerun. Expected: PASS.
- [ ] **Step 6: Commit** `feat: add lens, stream and quirk logic`.

### Task 3: Engine contract and fake

**Files:** Create `CameraEngine.kt`, `FakeCameraEngine.kt` (test fixtures) and `FakeCameraEngineTest.kt`.

**Interfaces:** Consumes Task 2 types. Produces:

```kotlin
enum class FailureReason { IN_USE, DISCONNECTED, DISABLED, SESSION_REFUSED, DEVICE_ERROR, NO_PERMISSION }
sealed interface EngineState {
    data object Closed : EngineState
    data object Opening : EngineState
    data object Previewing : EngineState
    data class Recording(val paused: Boolean) : EngineState
    data class Failed(val reason: FailureReason) : EngineState
}
enum class FlashMode { OFF, AUTO, ON, TORCH }
data class FocusPoint(val x: Float, val y: Float)   // 0..1 in the upright preview
data class SessionConfig(val lens: LensId, val mode: CaptureMode, val format: StillFormat, val video: VideoProfile?)
data class CaptureControls(val zoom: Float = 1f, val flash: FlashMode = FlashMode.OFF, val focus: FocusPoint? = null, val evIndex: Int = 0)
data class StillRequest(val deviceRotation: Int)
class CapturedFrame(val image: ImageData, val rotationDegrees: Int, val mirrored: Boolean, val result: TotalCaptureResult?) : AutoCloseable
sealed interface ImageData { class Jpeg(val bytes: ByteArray) : ImageData; class Yuv(val image: Image) : ImageData }
data class RecordingTarget(val file: ParcelFileDescriptor, val deviceRotation: Int, val withAudio: Boolean, val location: Location?)
enum class StopCause { USER, NO_SPACE, INTERRUPTED }
data class RecordingResult(val durationMs: Long, val cause: StopCause, val hasContent: Boolean)
class EngineException(val reason: FailureReason) : Exception()
```

`CameraEngine` is as in the spec, plus `val recordingEnded: SharedFlow<RecordingResult>` for stops the user did not request, `val recentErrors: List<String>` for the report, and `fun setAnalyzer(analyzer: ((Image) -> Unit)?)` for Scan. The analyzer's caller does not close the image; the engine does.

- [ ] **Step 1: Write failing `FakeCameraEngineTest`:** `open moves Closed, Opening, Previewing`; `capture before Previewing throws EngineException`; `failNext(reason) makes the next open end in Failed(reason)`; `interruptRecording() emits recordingEnded with INTERRUPTED and returns to Previewing`.
- [ ] **Step 2: Implement** the contract and `FakeCameraEngine(lenses)` with `failNext`, `interruptRecording` and a `captures` counter. Run the module tests. Expected: PASS.
- [ ] **Step 3: Commit** `feat: define camera engine contract`.

### Task 4: Camera2 preview

**Files:** Create `camera2/CapabilityReader.kt`, `camera2/Camera2Engine.kt`, `PreviewGeometry.kt`, `PreviewGeometryTest.kt`, and device test `Camera2EngineTest.kt`.

**Interfaces:** Produces `class Camera2Engine(context, quirks: QuirkRegistry) : CameraEngine`, `class CapabilityReader(manager: CameraManager) { fun readAll(): List<LensCapabilities> }`, and pure functions `outputRotation(sensorOrientation: Int, deviceRotation: Int, facing: Facing): Int` and `focusToSensor(point: FocusPoint, sensorOrientation: Int, mirrored: Boolean): FocusPoint`.

- [ ] **Step 1: Write failing `PreviewGeometryTest`.** Rotation for sensor 90: back lens at device 0/90/180/270 gives 90/180/270/0; front lens with sensor 270 gives 270/180/90/0. Centre focus stays at the centre for all inputs. For a back lens at 90, upright (0.25, 0.5) maps to sensor (0.5, 0.75).
- [ ] **Step 2: Implement the geometry** and pass the tests.
- [ ] **Step 3: Write failing `Camera2EngineTest`** (phone, camera permission granted by rule):
  - `every lens reports preview and JPEG sizes`
  - `open reaches Previewing within 5 s`
  - `20 rapid front/back switches end in Previewing on the last lens`
  - `close during Opening ends in Closed`
  - `changing mode on the same lens does not reopen the device`
- [ ] **Step 4: Implement `CapabilityReader` and `Camera2Engine`.** Use one `HandlerThread` and a `Mutex` around open, reconfigure and close; a newer `open` cancels a waiting one. If a session is refused, replan once with `reduced = true`, then fail with `SESSION_REFUSED`. On a device error, reopen once. On `IN_USE` or `DISCONNECTED`, retry when `AvailabilityCallback` reports the camera free. Use `CONTROL_ZOOM_RATIO` when `usesZoomRatio`, otherwise a centred crop.
- [ ] **Step 5: Run** `./gradlew :core:camera:connectedDebugAndroidTest`. Expected: PASS on the phone.
- [ ] **Step 6: Commit** `feat: add Camera2 preview engine`.

### Task 5: App shell, settings and device report (completes step 1)

**Files:** Create the rest of `core/settings`, all of `core/ui`, `PreviewSurface.kt`, `Permissions.kt`, `CaptureScreen.kt`, `SettingsScreen.kt`, `ReportExporter.kt`, `AppModule.kt`, plus `SettingsRepositoryTest.kt`.

**Interfaces:** Produces:

```kotlin
enum class PrivacyLevel { PRIVATE, STANDARD }
enum class VolumeKeyAction { SHUTTER, ZOOM, SYSTEM }
data class AppSettings(
    val privacy: PrivacyLevel = PrivacyLevel.PRIVATE, val saveLocation: Boolean = false,
    val format: StillFormat = StillFormat.JPEG, val quality: Int = 95,
    val grid: Boolean = false, val level: Boolean = false, val timerSeconds: Int = 0,
    val volumeKeys: VolumeKeyAction = VolumeKeyAction.SHUTTER,
    val folderUri: String? = null, val video: VideoProfile? = null, val stabilize: Boolean = true,
)
interface SettingsRepository { val settings: Flow<AppSettings>; suspend fun update(change: (AppSettings) -> AppSettings) }
```

- [ ] **Step 1: Write failing `SettingsRepositoryTest`:** defaults equal `AppSettings()`; every field survives a write and reopen; a corrupt file yields defaults; an unknown enum name yields that field's default; quality clamps to 50..100.
- [ ] **Step 2: Implement settings** and pass the tests.
- [ ] **Step 3: Build the shell.** Light, dark and dynamic colour theme. A `SurfaceView` preview sized with `setFixedSize` and letterboxed to the right aspect. A camera permission screen that explains the need, and links to system settings after permanent denial. Close the engine on stop and reopen on start.
- [ ] **Step 4: Build searchable settings** with one entry, "Export device report". It writes the JSON to the cache and shares it through a non-exported `FileProvider`.
- [ ] **Step 5: Verify on the phone:** the preview is upright and undistorted in all four rotations and on both cameras; the shared report opens as valid JSON without a serial number.
- [ ] **Step 6: Commit** `feat: add app shell, settings and device report`.

### Task 6: Metadata sanitizers and file names

**Files:** Create `JpegSanitizer.kt`, `Mp4Sanitizer.kt`, `FileNamer.kt`, their tests, and `SampleFiles.kt` (test builders for JPEG segments and MP4 boxes), in `core/media`.

**Interfaces:** Produces:

```kotlin
class SanitizeException(message: String) : IOException(message)
object JpegSanitizer { fun sanitize(input: ByteArray, exifOrientation: Int): ByteArray }
object Mp4Sanitizer { fun sanitize(channel: FileChannel) }   // edits in place, same length
class FileNamer(clock: Clock, random: () -> String) { fun name(privacy: PrivacyLevel, video: Boolean): String }
```

- [ ] **Step 1: Write failing `JpegSanitizerTest`.**
  - Input with EXIF including GPS, XMP, IPTC (APP13), a comment, MPF (APP2) and bytes after the image: none of the planted marker strings remain, and metadata-extractor (test-only dependency) finds only `Orientation`.
  - The ICC profile, APP0 and APP14 are byte-identical; everything from the first scan to end-of-image is byte-identical, including restart markers and multi-scan files.
  - Orientation 1 to 8 reads back correctly.
  - `SanitizeException` for empty input, a non-JPEG, a segment length past the end, and a missing end marker.
- [ ] **Step 2: Implement `JpegSanitizer`.** Keep an allowlist: APP0, APP14, APP2 only when it starts with `ICC_PROFILE\0`, and the image segments. Drop all else. Write a hand-built EXIF block holding one orientation tag directly after the start marker; ExifInterface would add extra tags.
- [ ] **Step 3: Write failing `Mp4SanitizerTest`.** Creation and modification times in `mvhd`, `tkhd` and `mdhd` become 0 for versions 0 and 1. `udta` and `meta` inside `moov` become type `free` with a zeroed payload. File length and `mdat` bytes do not change. It works with `moov` before or after `mdat`, and with a 64-bit box size. A box longer than its parent, or no `moov`, throws `SanitizeException`.
- [ ] **Step 4: Implement `Mp4Sanitizer`** by walking boxes without loading `mdat`. Validate all boxes before writing anything.
- [ ] **Step 5: Test and implement `FileNamer`.** Private gives 16 random hex characters with no prefix. Standard gives `IMG_yyyyMMdd_HHmmss_SSS` or `VID_…`. The extension comes from storage.
- [ ] **Step 6: Run** `./gradlew :core:media:testDebugUnitTest`. Expected: PASS.
- [ ] **Step 7: Commit** `feat: strip metadata from photos and videos`.

### Task 7: Encoding and saving photos

**Files:** Create `ImageEncoder.kt`, `MediaStorage.kt`, `PhotoSaver.kt`, `PhotoSaverTest.kt`, and device tests `ImageEncoderTest.kt`, `MediaStorageTest.kt`.

**Interfaces:** `core:media` must not depend on `core:camera`, so it defines its own input types, which `feature:capture` maps from `CapturedFrame`. `PrivacyLevel` and `StillFormat` come from `core:settings`.

```kotlin
sealed interface PhotoSource { class Jpeg(val bytes: ByteArray) : PhotoSource; class Yuv(val image: Image) : PhotoSource }
data class PhotoMetadata(val iso: Int?, val exposureNs: Long?, val aperture: Float?, val focalLengthMm: Float?, val takenAt: Instant, val location: Location?)
data class PhotoJob(val source: PhotoSource, val rotation: Int, val mirrored: Boolean, val metadata: PhotoMetadata, val format: StillFormat, val quality: Int, val privacy: PrivacyLevel, val folderUri: String?, val destination: Uri? = null)
sealed interface SaveResult {
    data class Saved(val uri: Uri, val usedFallbackFolder: Boolean) : SaveResult
    data class StripFailed(val retryAsIs: suspend () -> SaveResult) : SaveResult
    data class Failed(val outOfSpace: Boolean) : SaveResult
}
interface PhotoSaver { val busy: StateFlow<Boolean>; suspend fun save(job: PhotoJob): SaveResult }
interface PendingMedia { val descriptor: ParcelFileDescriptor; suspend fun publish(): Uri; suspend fun discard() }
interface MediaStorage { suspend fun create(name: String, mime: String, folderUri: String?): PendingMedia; suspend fun cleanUpOrphans() }
```

- [ ] **Step 1: Write failing `PhotoSaverTest`** with fake storage: three jobs waiting sets `busy`; a strip failure publishes nothing and returns `StripFailed`; `retryAsIs` saves the original; a write error discards the pending entry; cancelling the caller's scope does not cancel the save; Private never passes metadata or location to the encoder.
- [ ] **Step 2: Write failing `ImageEncoderTest`** (phone). A 4-colour YUV test image keeps its corner colours, upright, for rotations 0/90/180/270 and mirrored, in every format. Private output in every format has no EXIF except JPEG orientation. Standard JPEG and HEIC carry ISO, exposure and time. A JPEG source saved as JPEG in Private keeps its scan bytes.
- [ ] **Step 3: Write failing `MediaStorageTest`** (phone). A pending item is invisible to a normal query and visible after `publish`. `discard` removes it. `cleanUpOrphans` deletes only this app's pending items older than one hour. An inaccessible folder falls back to `DCIM/Camera` and reports it.
- [ ] **Step 4: Implement.** Pixels are rotated for HEIC, WebP and PNG. WebP uses `WEBP_LOSSY` on API 30 and later, `WEBP` on 29. HEIC is offered only when an HEVC or HEIC encoder exists. Call `cleanUpOrphans` at app start.
- [ ] **Step 5: Run** the JVM and phone tests for `:core:media`. Expected: PASS.
- [ ] **Step 6: Commit** `feat: encode and save photos`.

### Task 8: Still capture and live controls

**Files:** Create `camera2/StillCapture.kt`, `CaptureSequence.kt`, `CaptureSequenceTest.kt`. Modify `Camera2Engine.kt`, `Camera2EngineTest.kt`.

**Interfaces:** Completes `capture` and `update`. Produces the pure state machine `CaptureSequence(flash: FlashMode, canFocus: Boolean)` with `next(af: Int?, ae: Int?, elapsedMs: Long): Action`, where `Action` is `LOCK_FOCUS`, `PRECAPTURE`, `WAIT` or `SHOOT`.

- [ ] **Step 1: Write failing `CaptureSequenceTest`:** passive focus already locked with flash off shoots at once; AUTO flash with AE `FLASH_REQUIRED` runs precapture first; ON always runs precapture; fixed-focus lenses skip focus; focus that never settles still shoots at 1500 ms.
- [ ] **Step 2: Add failing phone tests:** a JPEG capture decodes at the planned size; a YUV capture matches its plan; the result timestamp equals the image timestamp; zoom 2x is reflected in the capture result; 10 captures in a row leave no unclosed image.
- [ ] **Step 3: Implement.** Match images to results by sensor timestamp. A tapped focus point holds 5 seconds or until the scene changes (detect with `CONTROL_AF_SCENE_CHANGE` where reported), then returns to continuous focus. Clamp zoom and exposure to the lens range.
- [ ] **Step 4: Run** `:core:camera` JVM and phone tests. Expected: PASS.
- [ ] **Step 5: Commit** `feat: add still capture and controls`.

### Task 9: Photo screen

**Files:** Create `CaptureViewModel.kt`, `Overlays.kt`, `CaptureViewModelTest.kt`, device test `CaptureScreenTest.kt`. Modify `CaptureScreen.kt`, `SettingsScreen.kt`.

**Interfaces:** Produces:

```kotlin
data class CaptureUiState(
    val mode: CaptureMode, val engine: EngineState, val choices: List<LensChoice>, val zoom: Float,
    val flash: FlashMode, val evIndex: Int, val countdown: Int?, val shutterEnabled: Boolean,
    val privacy: PrivacyLevel, val lastShot: Uri?, val message: CaptureMessage?, val recordingMs: Long?,
)
```

and `CaptureViewModel` with `onShutter()`, `onZoom(Float)`, `onLens(LensChoice)`, `onFlipCamera()`, `onFocus(FocusPoint)`, `onExposure(Int)`, `onMode(CaptureMode)`, `onFlash(FlashMode)`, `onRetry()`. `CaptureMessage` is a sealed interface with one case per message.

- [ ] **Step 1: Write failing `CaptureViewModelTest`** on the fake engine:
  - `shutter while Opening captures nothing`, and `shutter during a lens switch captures nothing`
  - `double tap captures once per frame`
  - `3 second timer counts 3, 2, 1 then captures`; a second press or leaving the screen cancels it
  - `busy saver disables shutter`
  - `StripFailed offers save as is` and saves nothing until chosen
  - `each FailureReason shows its message`, and retry reopens
  - `location is requested from the provider only when Standard and enabled`
- [ ] **Step 2: Implement the ViewModel** and pass the tests.
- [ ] **Step 3: Build the screen** as the spec's Interface section describes: pinch, tap, exposure drag, mode swipe, volume-key actions, grid and level. The exposure drag also has a slider, and pinch has the lens buttons and a zoom slider. The privacy control states the Private limits from the spec.
- [ ] **Step 4: Add settings** for format (hide HEIC without an encoder, note that PNG files are large), quality, folder, location, grid, level, timer and volume keys. Location permission is requested only when that switch turns on.
- [ ] **Step 5: Write `CaptureScreenTest`:** every clickable node has a label and is at least 48dp; the shutter works through its accessibility action.
- [ ] **Step 6: Verify on the phone:** take one photo per format and lens. Pull the files this step created and inspect them with `exiftool`. Private files show no camera, time or location tags.
- [ ] **Step 7: Commit** `feat: add photo screen`.

### Task 10: Video

**Files:** Create `camera2/Recorder.kt`, `VideoSaver.kt`, `VideoSaverTest.kt`, device test `RecordingTest.kt`. Modify `Camera2Engine.kt`, `CaptureViewModel.kt`, `CaptureViewModelTest.kt`, `CaptureScreen.kt`, `SettingsScreen.kt`.

**Interfaces:** Completes the recording functions. Produces `VideoSaver` with `suspend fun begin(privacy: PrivacyLevel, folderUri: String?): PendingMedia`, `suspend fun finish(media: PendingMedia, privacy: PrivacyLevel, hasContent: Boolean): SaveResult`, and `fun hasSpaceFor(bitRate: Int): Boolean`, which needs room for 30 seconds plus 100 MB.

- [ ] **Step 1: Write failing `VideoSaverTest`:** no content discards the entry; Private sanitizes before publishing; a sanitize failure returns `StripFailed` with the file kept pending; the space rule holds at its boundary.
- [ ] **Step 2: Add failing ViewModel tests:** an `INTERRUPTED` or `NO_SPACE` ending still saves the clip and shows why; no microphone permission records silently with a message; leaving the app stops and saves; mode and lens controls are disabled while recording.
- [ ] **Step 3: Write failing `RecordingTest`** (phone): a 3-second clip plays at the chosen size with audio; pausing for 2 seconds is not in the duration; a Private clip has a zero creation time; stopping within 200 ms creates no file and no crash.
- [ ] **Step 4: Implement** with `MediaRecorder` and a persistent input surface. Profiles come from `CamcorderProfile` intersected with the lens's sizes and frame rates, up to 4K60. A maximum file size triggers `NO_SPACE` before the disk is full. If a custom folder's descriptor is not seekable, record to the default folder and say so.
- [ ] **Step 5: Add the interface:** record, pause, elapsed time, torch, and settings for profile and stabilisation.
- [ ] **Step 6: Run all tests** for the changed modules, then check a call arriving mid-recording on the phone. Expected: PASS, and the clip is saved.
- [ ] **Step 7: Commit** `feat: add video recording`.

### Task 11: Scan mode

**Files:** Create `BarcodeAnalyzer.kt`, `ScanContent.kt`, `ScanSheet.kt`, `ScanContentTest.kt`, device test `BarcodeAnalyzerTest.kt`. Modify `app` navigation to show the sheet over the capture screen.

**Interfaces:** Produces `class BarcodeAnalyzer { fun analyze(image: Image): String? }` and:

```kotlin
sealed interface ScanContent {
    val display: String
    data class Web(override val display: String, val url: String, val asciiHost: String) : ScanContent
    data class Text(override val display: String) : ScanContent
    companion object { fun parse(raw: String): ScanContent }
}
```

- [ ] **Step 1: Write failing `ScanContentTest`:** `http` and `https` give `Web`; `javascript:`, `intent:`, `file:`, `tel:` and plain text give `Text` with no open action; control and bidirectional characters show as visible escapes; a non-ASCII host also shows its ASCII form; a 7000-character payload is kept whole for copying.
- [ ] **Step 2: Implement** and pass the tests.
- [ ] **Step 3: Write `BarcodeAnalyzerTest`** with bundled sample images: decodes QR, Data Matrix, EAN-13 and an inverted QR; returns null for a blank image.
- [ ] **Step 4: Implement the analyzer and sheet.** Drop frames while one is decoding, pause decoding while the sheet is open, and scroll long text. Copy, share and open are explicit buttons.
- [ ] **Step 5: Run** `:feature:scan` tests and scan a real code on the phone. Expected: PASS, and nothing opens by itself.
- [ ] **Step 6: Commit** `feat: add offline code scanning`.

### Task 12: Other apps and the lock screen

**Files:** Create `ExternalCaptureActivity.kt`, `SecureCaptureActivity.kt`, `SessionShots.kt`, device test `EntryPointsTest.kt`. Modify the manifest and `CaptureScreen.kt`.

**Interfaces:** Produces `class SessionShots { val shots: StateFlow<List<Uri>>; fun add(uri: Uri); fun clear() }`, held in memory only. Consumes `PhotoJob.destination`.

- [ ] **Step 1: Write failing `EntryPointsTest`:**
  - `IMAGE_CAPTURE` with an output URI writes there, adds nothing to the gallery and returns `RESULT_OK`; without one it returns a thumbnail whose longest side is at most 512 px
  - an unwritable output URI, and backing out, both return `RESULT_CANCELED`
  - `VIDEO_CAPTURE` returns the video's URI
  - the secure activity never shows `lastShot` from before the session, and its settings and share actions request an unlock
- [ ] **Step 2: Implement.** Register `STILL_IMAGE_CAMERA`, `VIDEO_CAMERA`, `IMAGE_CAPTURE`, `VIDEO_CAPTURE` and `STILL_IMAGE_CAMERA_SECURE`. External captures show a review step with retake and accept. The secure activity uses `setShowWhenLocked(true)` and clears `SessionShots` when it finishes or the screen turns off.
- [ ] **Step 3: Verify on the phone** by launching the camera from the locked screen and from another app.
- [ ] **Step 4: Commit** `feat: add external and lock screen capture`.

### Task 13: Acceptance

**Files:** Create device test `SoakTest.kt`, `docs/testing/release-checklist.md`. Modify `README.md`, `docs/devices/oneplus-10r.md`.

- [ ] **Step 1: Write `SoakTest`:** 50 consecutive photos produce 50 readable files; 20 rapid lens switches end in `Previewing`; the test then deletes only its own files.
- [ ] **Step 2: Write the checklist:** every format, lens, flash mode, rotation, recording profile, failure message, TalkBack, large text, denied permissions, and full storage.
- [ ] **Step 3: Run everything:** `./gradlew lintDebug testDebugUnitTest connectedDebugAndroidTest`, the manifest check on the release build, then the checklist by hand on the OnePlus. Fix failures; record real device limits, such as hidden lenses, in the device file.
- [ ] **Step 4: Update the README** with features, privacy limits, build steps and licence.
- [ ] **Step 5: Commit** `test: add acceptance checks and docs`.
