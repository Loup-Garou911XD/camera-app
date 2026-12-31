# Pro Camera Implementation Plan

> **For agentic workers:** Tasks 1 to 6 (the base) and 15 to 16 (joining, acceptance) are done by the main session with superpowers:executing-plans. Tasks 7 to 14 are done by three agents at the same time (superpowers:dispatching-parallel-agents), each in its own worktree with superpowers:test-driven-development. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add a Pro mode with manual controls, RAW, live aids, auto-level, bracketing and star trails, without changing how Scan, Photo and Video behave.

**Architecture:** The base extends the one Camera2 engine and adds an empty "seam" for each part: one controller, one state class, one action interface, one composable file and one strings file. The parts fill their own seams and never edit the engine, `CaptureViewModel.kt` or `CaptureContent.kt`. Decisions (value steps, output fallbacks, series, analysis) are plain Kotlin tested on the JVM.

**Tech Stack:** As before: Kotlin, Compose, Camera2, Hilt, DataStore. New Android API: `DngCreator`. No new libraries.

**Spec:** `docs/superpowers/specs/2026-12-31-pro-camera-design.md`

## Global Constraints

- minSdk 29, targetSdk 36, JDK 21, versions only in `gradle/libs.versions.toml`. No CameraX, no proprietary dependencies, no `INTERNET` permission.
- Every source file starts with `// SPDX-License-Identifier: GPL-3.0-or-later`.
- Logs never contain file names, locations or scan results.
- Every control has a label, a 48dp target and a non-gesture alternative, and works with the largest text and in both landscapes. UI text lives in string resources.
- No em dashes in code, comments, docs or commit messages. No tool or assistant attribution in commits.
- Pro is offered only on lenses with `manualSensor`, and never for photos other apps ask for.
- Shutter times and ISO go up to what the lens reports. The app adds no limit of its own.
- The preview never uses a shutter time above 1/10 s.
- Live frames: at most 640x480, at most 15 analysed per second, requested only while an aid is on.
- At most two RAW pictures are open at once. A RAW and photo pair counts as one waiting save.
- Work on branch `pro-camera`. Do not merge to `main` without being asked. Agents commit in their own worktree branch and never push.
- Install nothing locally, and nothing on the phone without the owner's yes for that version. Device tests touch only files they created.
- Use the emulator for everything it can do. Only one device test run at a time: wrap it in `flock ~/android-build/emulator.lock`. Force-stop the camera app first. Agents use `--max-workers=2` and never start or stop the emulator.

## Review Focus

1. The phone refuses RAW, photo and live frames together: the camera still opens, and the screen says why the aids are missing (Tasks 3, 10).
2. The app is left, or the lens is switched, during a 30 s exposure or in the middle of a series: finished photos are kept, nothing hangs, and the next start works (Tasks 4, 13, 14).
3. A crash or empty battery one hour into star trails: the picture so far is offered on the next start (Task 14).
4. One half of a RAW and photo pair fails, for lack of space or because it cannot be cleaned: the other half is kept, and the message is right (Task 8).
5. Values set on the back lens are carried to a lens with smaller ranges or fixed focus: limited or hidden, never sent to the camera as they were (Tasks 2, 7).

## File Structure

Package root is `io.github.loupgarou911xd.camera`, shortened to `…`. Sources live under `src/main/kotlin`, JVM tests under `src/test/kotlin`, device tests under `src/androidTest/kotlin`.

**Base (main session):**
- `core/camera`: modify `CameraEngine.kt`, `Capabilities.kt`, `StreamPlanner.kt`, `CaptureSequence.kt`, `camera2/*`, `FakeCameraEngine.kt`, `TestLens.kt`. Create `ManualControls.kt`, `WhiteBalanceMath.kt`.
- `core/media`: modify `PhotoJob.kt`, `PhotoSaver.kt`, `FileNamer.kt`, `ImageEncoder.kt`.
- `core/settings`: modify `AppSettings.kt`, `SettingsRepository.kt`. `feature/settings`: modify `SettingsContent.kt`.
- `feature/capture`: modify `CaptureViewModel.kt`, `CaptureContent.kt`, `CaptureScreen.kt`. Create the seams below, empty.

**Seams, each owned by one agent afterwards:**

| | A: Pro and RAW | B: Aids and auto-level | C: Series and headset |
|---|---|---|---|
| `feature/capture` | `ProController.kt`, `ProPanel.kt` | `AidsController.kt`, `AidsView.kt`, `FrameAnalysis.kt` | `SeriesController.kt`, `SeriesPanel.kt`, `SeriesPlanner.kt`, `StarTrails.kt`, `HardwareKeys.kt` |
| `core/media` | `DngWriter.kt`, `DngSanitizer.kt`, `PhotoSaver.kt` | `Straightener.kt` | `TrailStack.kt` |
| Texts | `strings_pro.xml` | `strings_aids.xml` | `strings_series.xml` |

---

## Part 0: Shared base

### Task 1: Two fixes, and what the emulator can prove

**Files:** Modify `Camera2Engine.kt`, `Camera2EngineTest.kt`, `RecordingTest.kt`. Create `docs/devices/emulator.md`.

- [ ] **Step 1: Write failing tests** `photoIsKeptWhenReleasingFocusFails` and `recorderThatCannotStartReportsAFailure`. The first makes `releaseFocusLock` throw `CameraAccessException` through an internal test hook and expects a readable photo. The second expects `EngineException(DEVICE_ERROR)` for an `IllegalStateException`, and `Previewing` afterwards.
- [ ] **Step 2: Run them** with `connectedDebugAndroidTest` for `:core:camera`. Expected: FAIL, the first with an `EngineException`, the second with an `IllegalStateException`.
- [ ] **Step 3: Implement.** A failed release is ignored once the photo exists. `startRecording` treats `IllegalStateException` like `IOException`.
- [ ] **Step 4: Run** all `:core:camera` device tests. Expected: PASS.
- [ ] **Step 5: Record the emulator.** Read `dumpsys media.camera` and write its manual, focus, RAW and output limits to `docs/devices/emulator.md`, with a list of what only the phone can prove.
- [ ] **Step 6: Commit** `fix: keep photos when focus cannot be released`.

### Task 2: Manual controls in the engine

**Files:** Create `ManualControls.kt`, `WhiteBalanceMath.kt` and their tests. Modify `Capabilities.kt`, `CapabilityReader.kt`, `CameraEngine.kt`, `CaptureSequence.kt`, `Camera2Engine.kt`, `StillCapture.kt`, `FakeCameraEngine.kt`, `TestLens.kt`, `Camera2EngineTest.kt`.

**Interfaces, produced:**

```kotlin
data class ManualExposure(val iso: Int, val shutterNs: Long)
sealed interface WhiteBalance {
    data object Auto : WhiteBalance
    data object Locked : WhiteBalance
    data class Preset(val awbMode: Int) : WhiteBalance
    data class Temperature(val kelvin: Int) : WhiteBalance
}
data class ManualControls(
    val exposure: ManualExposure? = null,
    val focusDioptres: Float? = null,
    val whiteBalance: WhiteBalance = WhiteBalance.Auto,
)
fun ManualControls.limitedTo(lens: LensCapabilities): ManualControls
fun previewExposure(wanted: ManualExposure, lens: LensCapabilities): ManualExposure
object ExposureSteps {                       // thirds of a stop, always including both ends
    fun shutter(lens: LensCapabilities): List<Long>
    fun iso(lens: LensCapabilities): List<Int>
}
data class CameraReadings(val iso: Int?, val shutterNs: Long?, val focusDioptres: Float?)

// LensCapabilities gains
val isoMin: Int; val isoMax: Int; val shutterMinNs: Long; val shutterMaxNs: Long
val closestFocusDioptres: Float              // 0 means fixed focus
val awbModes: List<Int>; val canSetTemperature: Boolean; val rawSize: PixelSize?
// CaptureControls gains        val manual: ManualControls = ManualControls()
// StillRequest gains           val manual: ManualControls? = null    replaces the controls for one photo
// CameraEngine gains           val readings: StateFlow<CameraReadings?>
```

- [ ] **Step 1: Write failing JVM tests:**
  - `limitedTo`: ISO 6400 and 30 s on a lens with 100 to 1600 and 1/5 s become 1600 and 1/5 s; focus becomes null on fixed focus; an unknown preset or an unsupported temperature becomes `Auto`; everything becomes automatic without `manualSensor`
  - `previewExposure`: ISO 100 at 1/50 s is unchanged; ISO 100 at 1 s becomes ISO 1000 at 1/10 s; ISO 400 at 30 s stops at the lens's highest ISO at 1/10 s
  - `ExposureSteps`: starts and ends exactly at the lens limits, never repeats, and neighbours differ by at most 1/3 stop within 2 percent
  - `WhiteBalanceMath.gains(kelvin, calibration)`: at the calibration's own D65 illuminant it matches the inverse of the neutral colour within 1 percent; blue gain falls and red gain rises from 3,000 K to 8,000 K; the smallest gain is 1
  - `CaptureSequence` skips focus when focus is manual, and skips the flash measurement when exposure is manual
- [ ] **Step 2: Run** `:core:camera:testDebugUnitTest`. Expected: FAIL to compile, then FAIL on values.
- [ ] **Step 3: Implement.** White balance follows the DNG method: interpolate `SENSOR_COLOR_TRANSFORM1/2` by inverse temperature, take the neutral colour of the white point, invert it, and use `SENSOR_FORWARD_MATRIX` to sRGB as the colour matrix. `canSetTemperature` needs `MANUAL_POST_PROCESSING` and those matrices. Manual exposure sets `CONTROL_AE_MODE_OFF` and a post-RAW boost of 100 where supported. The preview uses `previewExposure`; the photo uses the wanted values. `StillCapture.take` waits for the shutter time plus 10 s.
- [ ] **Step 4: Write failing device tests**, skipped with `assumeTrue` where the camera lacks the feature: `photoUsesTheManualExposure` (result within 5 percent), `focusDistanceReachesThePhoto`, `oneRequestCanReplaceTheControls`, `readingsFollowTheCamera`.
- [ ] **Step 5: Implement and run** both suites. Expected: PASS.
- [ ] **Step 6: Commit** `feat: add manual controls to the camera engine`.

### Task 3: RAW and live frames as outputs

**Files:** Modify `StreamPlanner.kt`, `StreamPlannerTest.kt`, `CameraEngine.kt`, `Capabilities.kt`, `Camera2Engine.kt`, `StillCapture.kt`, `FakeCameraEngine.kt`, `Camera2EngineTest.kt`, and every `when` over `CaptureMode`.

**Interfaces, produced:**

```kotlin
enum class CaptureMode { SCAN, PHOTO, PRO, VIDEO }
enum class RawChoice { OFF, WITH_PHOTO, ONLY }              // in core:settings
// SessionConfig gains          val raw: RawChoice = OFF, val liveFrames: Boolean = false
data class StreamPlan(val preview: PixelSize, val still: PixelSize?, val stillIsYuv: Boolean,
                      val raw: PixelSize?, val analysis: PixelSize?, val video: PixelSize?)
object StreamPlanner { fun plans(lens: LensCapabilities, config: SessionConfig): List<StreamPlan> }  // in the order to try
class RawPicture(val image: Image, val characteristics: CameraCharacteristics, val result: TotalCaptureResult)
class CapturedFrame(val photo: ImageData?, val raw: RawPicture?, val rotationDegrees: Int, val mirrored: Boolean,
                    val result: TotalCaptureResult?, …)      // replaces image
// CameraEngine gains           val liveFrames: StateFlow<Boolean>
```

- [ ] **Step 1: Write failing `StreamPlannerTest` cases:** existing setups give the same first two plans as today; RAW with a HEIC photo and live frames gives, in order, YUV with all four outputs, JPEG with all four, JPEG without live frames, then that with the smaller preview; RAW only has no photo output; live frames fit in 640x480 and match the preview's shape within 2 percent; `raw` is ignored on a lens without `rawSize`.
- [ ] **Step 2: Run.** Expected: FAIL.
- [ ] **Step 3: Implement** the planner, then the engine: try the plans in order, publish `liveFrames`, and pair photo and RAW with one result by timestamp. The RAW reader holds two pictures, and `capture` waits for a free one. If one of the two pictures does not arrive in time, the frame carries the other.
- [ ] **Step 4: Write failing device tests:** `rawAndPhotoShareOneResult` (skipped without RAW), `liveFramesRunNextToPhotos`, `refusedOutputsFallBack` (a test hook refuses the first two plans; expects `Previewing` and `liveFrames` false).
- [ ] **Step 5: Implement and run** both suites. Expected: PASS, and all earlier engine tests still pass.
- [ ] **Step 6: Commit** `feat: add RAW and live frames to the camera engine`.

### Task 4: Continuous capture

**Files:** Modify `CameraEngine.kt`, `Camera2Engine.kt`, `StillCapture.kt`, `FakeCameraEngine.kt`. Create device test `ContinuousCaptureTest.kt`.

**Interfaces, produced:** `fun captureContinuously(request: StillRequest): Flow<CapturedFrame>`. The preview pauses while it is collected. The collector closes each frame. Cancelling aborts the exposure in progress and restarts the preview. `CapturedFrame` gains `startedNs: Long?` and `exposureNs: Long?`. The fake emits a frame each time the test calls `emitFrame()`, and ends with an `EngineException` after `interruptSeries(reason)`.

- [ ] **Step 1: Write failing device tests:** `framesFollowEachOther` (5 frames, increasing `startedNs`, all readable), `cancellingRestartsThePreview` (new preview results within 3 s), `slowCollectorLosesNothingAndLeaksNothing` (`openStillImages` is 0 afterwards), `closingEndsTheFlow`.
- [ ] **Step 2: Run.** Expected: FAIL to compile.
- [ ] **Step 3: Implement.** Stop the repeating request and keep two photo requests queued, adding the next when one starts. If the collector falls behind, pause queueing instead of dropping frames.
- [ ] **Step 4: Run** the suite. Expected: PASS.
- [ ] **Step 5: Measure the gap on the phone, with the owner's yes** to install the engine's helper test app and their tap to allow it the camera: 6 exposures of 10 s each, with and without RAW. Gap = next start minus this start minus this exposure. Expected: at most 0.5 s. Write the numbers to `docs/devices/oneplus-10r.md`. If it is more, stop and discuss before Task 14.
- [ ] **Step 6: Commit** `feat: add continuous capture for long series`.

### Task 5: Settings and saving that all parts share

**Files:** Modify `AppSettings.kt`, `MediaTypes.kt`, `SettingsRepository.kt`, `SettingsContent.kt`, `PhotoJob.kt`, `FileNamer.kt`, `ImageEncoder.kt`, `PhotoSaver.kt` and their tests. Create `Straightener.kt` and `DngWriter.kt` as empty seams.

**Interfaces, produced:**

```kotlin
enum class SeriesKind { OFF, EXPOSURE, FOCUS, STAR_TRAILS }
enum class ExposureStep(val stops: Float) { THIRD(1 / 3f), HALF(0.5f), ONE(1f), TWO(2f) }
// AppSettings gains
val raw: RawChoice = OFF; val rawExplained: Boolean = false
val histogram: Boolean = false; val peaking: Boolean = false; val zebra: Boolean = false; val autoLevel: Boolean = false
val series: SeriesKind = OFF; val exposureShots: Int = 3; val exposureStep: ExposureStep = ONE
val focusShots: Int = 5; val trailMinutes: Int = 30; val keepTrailShots: Boolean = false    // 0 minutes = until Stop
val headsetShutter: Boolean = true
// PhotoSource gains            class Picture(val bitmap: Bitmap)   upright, recycled on close
// PhotoJob gains               val raw: RawSource? = null, val tilt: Float? = null, val name: String? = null
class RawSource(val picture: Image, val characteristics: CameraCharacteristics, val result: CaptureResult, val onClose: () -> Unit)
// PhotoJob.source becomes nullable for RAW only
// FileNamer gains              fun numbered(base: String, index: Int): String      base_1, base_2
// ImageEncoder gains           suspend fun decode(source: PhotoSource, rotation: Int, mirrored: Boolean): Bitmap
fun straighten(bitmap: Bitmap, tilt: Float): Bitmap          // Straightener.kt, returns the bitmap itself for now
interface DngWriter { suspend fun write(raw: RawSource, rotation: Int, privacy: PrivacyLevel, metadata: PhotoMetadata?): ByteArray }
```

- [ ] **Step 1: Write failing tests:** every new setting survives a round trip, and broken values fall back to defaults; shot counts are limited to 3, 5 or 7 for exposure and 3 to 10 for focus; a given `name` is used for the file; `numbered("a", 2)` is `a_2`; a `Picture` is encoded upright in every format (device test); the settings screen shows Auto-level and Headset button with their notes.
- [ ] **Step 2: Run.** Expected: FAIL.
- [ ] **Step 3: Implement**, with all existing behaviour unchanged.
- [ ] **Step 4: Run** the unit tests and the `:core:media` and `:feature:settings` device tests. Expected: PASS.
- [ ] **Step 5: Commit** `feat: add settings and saving for the Pro camera`.

### Task 6: Pro mode and the three seams

**Files:** Modify `CaptureViewModel.kt`, `CaptureContent.kt`, `CaptureScreen.kt` and their tests. Create all `feature/capture` seam files and the three strings files.

**Interfaces, produced:**

```kotlin
class ShotContext(
    val scope: CoroutineScope, val engine: CameraEngine, val settings: SettingsRepository,
    val state: StateFlow<CaptureUiState>,
    val setManual: (ManualControls) -> Unit,                 // limits to the lens, then updates the engine
    val shoot: suspend (request: ManualControls?, name: String?) -> Boolean,   // takes and hands over to the saver
    val save: suspend (PhotoJob) -> SaveResult, val report: (CaptureMessage) -> Unit,
)
interface ProActions { … }      class ProController(context: ShotContext) : ProActions { val state: StateFlow<ProState> }
interface AidActions { … }      class AidsController(…) : AidActions { val state: StateFlow<AidState>; fun tiltForPhoto(): Float? }
interface SeriesActions { … }   class SeriesController(…) : SeriesActions {
    val state: StateFlow<SeriesState>
    val takesOver: Boolean                                   // true when the shutter should start a series
    suspend fun run(settings: AppSettings); fun stop()
}
// CaptureUiState gains   canUsePro, pro: ProState, aids: AidState, series: SeriesState, readings, liveFrames, exposingFor: Long?
// CaptureActions extends ProActions, AidActions, SeriesActions
@Composable internal fun ProPanel(state: CaptureUiState, actions: ProActions, modifier: Modifier)
@Composable internal fun SeriesPanel(state: CaptureUiState, actions: SeriesActions, modifier: Modifier)
@Composable internal fun AidsButton(state, actions); @Composable internal fun AidsOverlay(state, displayDegrees, modifier)
internal fun onHardwareKey(event: NativeKeyEvent, state: CaptureUiState, actions: CaptureActions): Boolean
```

- [ ] **Step 1: Write failing ViewModel tests:** Pro appears only with `manualSensor` and never after `useOnly`; switching from Pro to a lens without it falls back to Photo; the session asks for RAW only in Pro, and for live frames only with an aid on in Photo or Pro; `exposingFor` is set during a photo of 1 s or longer; leaving during a long exposure waits at most 10 s, then reports `PhotoGivenUp` on return; manual values survive a lens change within limits, and a new ViewModel starts on Auto; a shutter press during a series stops it.
- [ ] **Step 2: Write failing screen tests:** four modes fit on one line with the largest text on a 320 dp wide screen, by scrolling if needed; the countdown shows during a long exposure; the existing screen tests pass unchanged except for the number of modes.
- [ ] **Step 3: Run.** Expected: FAIL.
- [ ] **Step 4: Implement** with empty seams that show nothing. `Camera2Engine`'s own wait before closing follows the same 10 s limit.
- [ ] **Step 5: Run the complete check** (build, lint, unit tests, all device tests at both screen sizes, release manifest). Expected: PASS. Push for CI.
- [ ] **Step 6: Commit** `feat: add the Pro mode and places for its parts`.

---

## Part A: Pro controls and RAW (agent 1)

### Task 7: The Pro dial

**Files:** `ProController.kt`, `ProPanel.kt`, `strings_pro.xml`. Test: `ProControllerTest.kt`, `ProPanelTest.kt` (device).

**Interfaces:** Consumes `ManualControls`, `ExposureSteps`, `CameraReadings`, `ShotContext.setManual`. Produces `ProState(open: Boolean, tab: ProTab, tabs: List<ProTab>, focusPosition: Float?)` and `ProTab { BRIGHTNESS, ISO, SHUTTER, FOCUS, WHITE_BALANCE }`.

- [ ] **Step 1: Write failing tests:**
  - changing ISO from Auto takes the shutter time from the readings, rounded to the nearest step; changing the shutter does the same for ISO; Auto clears both
  - with no readings yet, the starting values are ISO 100 and 1/60 s, within the lens limits
  - the brightness tab disappears while exposure is manual, the focus tab on fixed focus, and the temperature slider without `canSetTemperature`
  - automatic flash turns to off when exposure becomes manual, and is not offered
  - focus position 0 to 1 maps evenly in dioptres, with 1 as far away
  - shutter labels: 100,000 ns is `1/10000`, 16,666,667 ns is `1/60`, 500,000,000 ns is `0.5 s`, 32 s is `32 s`
  - screen: plus and minus change one step and are at least 48 dp; the panel covers neither the shutter nor the mode row in portrait and both landscapes at the largest text; TalkBack labels include the value
- [ ] **Step 2: Run.** Expected: FAIL. **Step 3: Implement. Step 4: Run.** Expected: PASS.
- [ ] **Step 5: Commit** `feat: add the Pro dial`.

### Task 8: DNG files

**Files:** `DngWriter.kt`, `DngSanitizer.kt`, `PhotoSaver.kt`, plus the RAW choice in `ProPanel.kt`. Test: `DngSanitizerTest.kt`, `PhotoSaverTest.kt`, `DngWriterTest.kt` (device).

**Interfaces:** Produces `object DngSanitizer { fun sanitize(file: ByteArray) }`, in place, throwing `SanitizeException`; and `SaveResult.Saved` gains `missing: Part? = null` with `enum class Part { PHOTO, RAW }`.

- [ ] **Step 1: Write failing `DngSanitizerTest`** with a small TIFF built in the test, in both byte orders: date, software, description, artist, maker, model, serial, GPS and EXIF dates are zeroed; `UniqueCameraModel`, colour matrices, noise profile, lens correction and picture data are unchanged; a cut-off file, a loop of directories and an offset outside the file throw `SanitizeException`. A test parser that shares no code with the sanitizer accepts only a written list of tags.
- [ ] **Step 2: Write failing `PhotoSaverTest` cases:** a pair gives two files with one name; RAW failing keeps the photo with `missing = RAW`, and the other way round; a pair counts once towards `busy`; both sources are closed on every path; a DNG that cannot be cleaned gives `StripFailed` for the DNG only.
- [ ] **Step 3: Run.** Expected: FAIL. **Step 4: Implement.** The DNG is written first, so that the camera's RAW picture is released early. The mime type is `image/x-adobe-dng`.
- [ ] **Step 5: Add the RAW choice** to the panel, with the one-time sentence about the phone model, the note about zoom, and messages for a missing half. Write their tests first.
- [ ] **Step 6: Run** the unit tests and the `:core:media` and `:feature:capture` device tests. Expected: PASS; DNG tests that need a RAW camera are skipped if the emulator has none, and listed in the report.
- [ ] **Step 7: Commit** `feat: save RAW photos as DNG`.

---

## Part B: Live aids and auto-level (agent 2)

### Task 9: Frame analysis

**Files:** `FrameAnalysis.kt`. Test: `FrameAnalysisTest.kt`.

**Interfaces:** Produces `class LumaFrame(val width: Int, val height: Int, val rowStride: Int, val pixels: ByteBuffer)`, `fun histogram(frame): IntArray` (64 bins), `fun edges(frame, into: ByteArray)` and `fun bright(frame, into: ByteArray)`, which mark pixels with 1.

- [ ] **Step 1: Write failing tests** on made-up pictures: a flat grey picture fills one bin and marks nothing; a black and white border marks only pixels within one pixel of it; a soft ramp marks nothing; 250 and above counts as bright and 249 does not; a row stride larger than the width is respected; one 640x480 frame takes under 15 ms on the JVM after warming up.
- [ ] **Step 2: Run.** Expected: FAIL. **Step 3: Implement** (edges with a 3x3 Sobel filter and a fixed limit). **Step 4: Run.** Expected: PASS.
- [ ] **Step 5: Commit** `feat: analyse live frames`.

### Task 10: Histogram, peaking and zebra on screen

**Files:** `AidsController.kt`, `AidsView.kt`, `strings_aids.xml`. Test: `AidsControllerTest.kt`, `AidsViewTest.kt` (device).

- [ ] **Step 1: Write failing tests:** frames are analysed at most 15 times a second and dropped while one is in work; the analyzer is set only in Photo and Pro with an aid on, and removed otherwise, so that Scan keeps its own; aids that need frames are shown as unavailable, with the reason, when `liveFrames` is false; peaking is not offered on fixed focus; the overlay maps a mark in each corner correctly for display rotations 0, 90 and 270 and for the mirrored front camera; menu entries carry their state for TalkBack.
- [ ] **Step 2: Run.** Expected: FAIL. **Step 3: Implement. Step 4: Run**, and look at screenshots of each aid in portrait and both landscapes. Expected: PASS.
- [ ] **Step 5: Commit** `feat: add histogram, peaking and zebra`.

### Task 11: Auto-level

**Files:** `Straightener.kt`, `AidsController.kt`. Test: `StraightenerTest.kt`, `StraightenPhotoTest.kt` (device).

**Interfaces:** Produces `fun straightCrop(width: Int, height: Int, degrees: Float): PixelSize` and the real `straighten`.

- [ ] **Step 1: Write failing tests:** the crop keeps the shape within one pixel and lies fully inside the turned picture for 1, 5 and 15 degrees and for both orientations; tilts under 0.3 and over 15 degrees change nothing; `tiltForPhoto` is null when the phone lies too flat, when the setting is off, and in Video; a tilted line in a test picture is level within 0.3 degrees afterwards; Private and Standard details stay as before; running out of memory saves the photo unturned and reports it.
- [ ] **Step 2: Run.** Expected: FAIL. **Step 3: Implement. Step 4: Run.** Expected: PASS.
- [ ] **Step 5: Commit** `feat: straighten photos automatically`.

---

## Part C: Series, star trails and headset (agent 3)

### Task 12: Bracketing plans and the headset button

**Files:** `SeriesPlanner.kt`, `HardwareKeys.kt`. Test: `SeriesPlannerTest.kt`, `HardwareKeysTest.kt`.

**Interfaces:** Produces `SeriesPlanner.exposure(base: ManualExposure, shots: Int, stepStops: Float, lens): List<ManualExposure>` and `SeriesPlanner.focus(near: Float, far: Float, shots: Int): List<Float>`.

- [ ] **Step 1: Write failing tests:** 3 shots at 1 stop around 1/100 s and ISO 100 give 1/200, 1/100 and 1/50 s at ISO 100; the shutter limit moves the rest into ISO; shots outside both limits are left out and the base always stays; the order is dark to bright; focus steps are even in dioptres and include both ends; near and far may be given in either order. Headset: one press fires after 300 ms, two presses do nothing, nothing happens with the setting off, and volume keys behave as before.
- [ ] **Step 2: Run.** Expected: FAIL. **Step 3: Implement. Step 4: Run.** Expected: PASS.
- [ ] **Step 5: Commit** `feat: plan bracketing and add the headset shutter`.

### Task 13: Running a bracketing series

**Files:** `SeriesController.kt`, `SeriesPanel.kt`, `strings_series.xml`. Test: `SeriesControllerTest.kt`, `SeriesPanelTest.kt` (device).

- [ ] **Step 1: Write failing tests:** each photo gets its own values and the names `base_1`, `base_2` and so on; the next photo waits while the saver is busy; flash is off during the series and comes back afterwards; focus and white balance stay fixed; Stop, leaving the app and a failed photo keep what was taken and say how many; the timer counts down once; the controls from before return on every path; the panel shows the real number of shots and progress.
- [ ] **Step 2: Run.** Expected: FAIL. **Step 3: Implement. Step 4: Run.** Expected: PASS.
- [ ] **Step 5: Commit** `feat: add exposure and focus bracketing`.

### Task 14: Star trails

**Files:** `StarTrails.kt`, `TrailStack.kt`, `SeriesController.kt`, `SeriesPanel.kt`. Test: `StarTrailsTest.kt`, `TrailStackTest.kt` (device).

**Interfaces:** Consumes `captureContinuously`, `ImageEncoder.decode`, `PhotoSource.Picture`. Produces `class TrailStack(folder: File) { fun add(bitmap: Bitmap); val picture: Bitmap?; suspend fun keep(); companion suspend fun leftover(folder): Bitmap?; fun discard() }`.

- [ ] **Step 1: Write failing `TrailStackTest`:** the result is the brightest value per pixel and channel whatever the order; `keep` replaces the old copy only after the new one is complete; a half-written copy is ignored; at most two full-size bitmaps are in memory.
- [ ] **Step 2: Write failing `StarTrailsTest`:** it is offered only on lenses that allow 4 s or more; the shot length starts at the longest the lens allows but at most 30 s, and can be set up to the lens limit; focus starts at far away; the check before the start warns about battery and space; a copy is kept every 10 shots; the total time ends the series after the current exposure; Stop, leaving, a lost camera, low space, battery below 5 percent while not charging, and severe heat each save one photo and give the right reason; stopping before the first shot saves nothing; "keep the shots" saves each under `base_n`, and the space shown matches the number of shots; a leftover is offered once on the next start, but not on the lock screen; the finished photo follows the privacy level and format from when the series began.
- [ ] **Step 3: Run.** Expected: FAIL.
- [ ] **Step 4: Implement** with `BlendMode.LIGHTEN` on a software canvas. The copy is lossless, in the app's private storage. The screen dims after 10 s through the window's brightness and returns on touch.
- [ ] **Step 5: Run.** Expected: PASS. Then run a 3 minute series on the emulator. Expected: one photo, and memory that does not grow after the third shot.
- [ ] **Step 6: Commit** `feat: add star trails`.

---

### Task 15: Joining

- [ ] **Step 1: Check each branch** against its row in the seam table with `git diff --name-only`. A file outside it needs a ruling before joining.
- [ ] **Step 2: Join A, then B, then C** into `pro-camera`, running the complete check after each one. Fix a failure before the next.
- [ ] **Step 3: Write tests for combinations** no part could test alone: RAW and photo with an aid on; auto-level with RAW and photo (the DNG is untouched); a series with RAW and photo; star trails with an aid on (the aid pauses); all panels at the largest text on a 320 dp wide screen.
- [ ] **Step 4: Extend `SoakTest`** with 20 RAW and photo shots in a row, skipped without RAW. Run the complete check. Expected: PASS. Push for CI.
- [ ] **Step 5: Commit** `test: check the Pro parts together`.

### Task 16: Acceptance

**Files:** Modify `docs/testing/release-checklist.md`, `docs/devices/oneplus-10r.md`, `README.md`.

- [ ] **Step 1: One review of the whole branch** by a fresh reviewer, then one round of fixes, each with a test that failed first.
- [ ] **Step 2: Extend the checklist** with the spec's phone list, and update the README.
- [ ] **Step 3: Phone session with the owner**, after their yes to install: manual values against saved details, a 32 s photo, near and far focus, a Private DNG opened in a RAW editor, all four outputs together, both bracketing kinds, 15 minutes of star trails, the headset button, TalkBack in Pro.
- [ ] **Step 4: Run the complete check and CI.** Expected: PASS.
- [ ] **Step 5: Commit** `docs: record the Pro camera checks`, then ask the owner about merging.
