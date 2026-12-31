# Night Mode Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** In the dark, one press gives a photo merged from 6 to 15 aligned shots that is clearly cleaner and brighter than a normal one.

**Architecture:** A new Android-free module `core:imaging` aligns and merges uncompressed pictures as they arrive. The engine delivers them through the existing `captureContinuously`, with as little processing as the camera allows. A night part in `feature:capture` decides when to use it, runs the shots behind `ShotContext`, and hands the result to the normal saver.

**Tech Stack:** Kotlin, coroutines, Camera2, Compose. No new libraries. If Task 1 misses its target, the owner decides about OpenGL ES or the NDK before Task 2.

**Spec:** `docs/superpowers/specs/2026-12-31-night-mode-design.md`

## Global Constraints

- The rules in `CLAUDE.md` apply: no CameraX, no `INTERNET` permission, versions only in the catalog, SPDX header, labels and 48 dp targets, largest text, both landscapes, no em dashes, no attribution.
- `core:imaging` has no Android imports and depends on no other module.
- Night is offered only in Photo mode, on lenses with `manualSensor` and uncompressed pictures, and never for photos other apps ask for. Auto is the default.
- Dark means that the automatic exposure needs more light than ISO 800 at 1/16 s gives; bright again at half of that.
- In the hand: single shots up to 1/15 s, 3 s in total. Lying still: up to 1 s, 10 s in total. Always 6 to 15 shots.
- No more than four full pictures in memory. Pictures above 16 megapixels use the lens's next smaller size.
- Target: at most 4 s of merging after the last shot, for 12 shots of 12.6 megapixels on the OnePlus 10R.
- One good shot is enough: every failure ends in an ordinary photo, never in none.
- Work on branch `night-mode`. No merge to `main` without being asked. Nothing is installed on the phone without the owner's yes for that version. Real test pictures stay outside the repository.

## Review Focus

1. The user moves the phone away, presses again or leaves the app after two shots: a photo is saved from what is there (Tasks 3, 7).
2. A person walks through the picture: no second outline and no hard edge around them (Task 3).
3. A lamp in an otherwise black scene: it keeps its shape and colour, and black stays black (Task 4).
4. The light changes around the limit, or the moon lights up just before the press: the camera does not restart again and again, and the photo is not lost (Tasks 5, 6).
5. The next photo is taken while the last one is still merging: neither is lost, and memory stays bounded (Tasks 7, 8).

## File Structure

Package root is `io.github.loupgarou911xd.camera`, shortened to `…`.

- `core/imaging` (new): `YuvPicture.kt`, `Pyramid.kt`, `Aligner.kt`, `Merger.kt`, `NoiseModel.kt`, `Brightness.kt`, `InParallel.kt`; tests with `Scenes.kt`, which draws scenes with known noise, shifts and moving objects.
- `core/camera`: modify `CameraEngine.kt`, `Capabilities.kt`, `CapabilityReader.kt`, `StreamPlanner.kt`, `Camera2Engine.kt`, the fake and the test lens.
- `core/settings`: `NightChoice` and its setting.
- `feature/capture`: `NightPlanner.kt`, `NightController.kt`, `NightView.kt`, `NightShots.kt`, `strings_night.xml`, `ic_moon.xml`; small changes in `CaptureViewModel.kt`, `CaptureContent.kt`, `CaptureScreen.kt`, `ShotContext.kt`.

---

### Task 1: Is it fast enough?

**Files:** Create the module `core/imaging` with `YuvPicture.kt`, `Pyramid.kt`, `InParallel.kt`, a rough `Aligner.kt` and `Merger.kt`; test `PyramidTest.kt`; device test `MergeSpeedTest.kt`. Modify `settings.gradle.kts`.

**Interfaces, produced:**

```kotlin
class YuvPicture(val width: Int, val height: Int, val y: ByteBuffer, val yStride: Int,
                 val u: ByteBuffer, val v: ByteBuffer, val uvStride: Int, val uvPixelStride: Int)
class Luma(val width: Int, val height: Int, val data: ByteArray)
class Pyramid(val levels: List<Luma>) { companion object { suspend fun of(picture: YuvPicture): Pyramid } }   // each level a quarter of the size
class TileShifts(val tile: Int, val columns: Int, val rows: Int, val dx: FloatArray, val dy: FloatArray)
object Aligner { suspend fun align(base: Pyramid, other: Pyramid): TileShifts }
class Merger(base: YuvPicture) { suspend fun add(other: YuvPicture, shifts: TileShifts); val shots: Int }
suspend fun inRows(height: Int, block: (IntRange) -> Unit)      // splits the work over all cores
```

- [ ] **Step 1: Write `PyramidTest`:** a 64x48 picture gives levels of 64x48, 32x24 and 16x12; a grey picture stays the same grey on each; padded rows are ignored.
- [ ] **Step 2: Run** `:core:imaging:testDebugUnitTest`. Expected: FAIL to compile. **Step 3: Implement** the pyramid and `inRows`. **Step 4: Run.** Expected: PASS.
- [ ] **Step 5: Write a rough but complete merge:** tiles of 32 pixels, search from coarse to fine, whole-pixel shifts, weighted sums with 16 bits.
- [ ] **Step 6: Write `MergeSpeedTest`**, skipped unless `mergeShots` is given: merges that many generated pictures of 4096x3072 and logs the time per step and the highest memory use.
- [ ] **Step 7: Measure on the phone,** with the owner's yes to install the test app: 12 shots, three times. Expected: at most 4 s each. The time that counts is what remains after the last shot, since merging starts while shots are still taken. Write the numbers to `docs/devices/oneplus-10r.md`.
- [ ] **Step 8: If it is slower than 4 s,** find the slowest step and improve it once. If it is still slower, stop and let the owner choose.
- [ ] **Step 9: Commit** `feat: start the imaging module with a measured merge`.

### Task 2: Alignment

**Files:** `Aligner.kt`, `Scenes.kt` (test), `AlignerTest.kt`.

**Interfaces, produced:** `TileShifts` gains `val difference: FloatArray`, the mean difference per tile after alignment. `Scenes.shot(scene, dx, dy, degrees, noise, seed): YuvPicture` for all later tests.

- [ ] **Step 1: Write failing tests** on drawn scenes with noise like ISO 3200:
  - shifts of 0, 0.5, 3.25, 17 and 60 pixels are found to within 0.5 pixel in tiles with structure
  - a rotation of 1 degree is found to within 0.5 pixel in every tile with structure
  - a flat, dark tile takes the shift of its neighbours instead of following the noise
  - a shift beyond 96 pixels gives a large `difference` instead of a wrong match
- [ ] **Step 2: Run.** Expected: FAIL. **Step 3: Implement:** pyramid search with the candidates of three coarser neighbours, then a parabola through the best match for fractions. **Step 4: Run.** Expected: PASS.
- [ ] **Step 5: Commit** `feat: align shots in tiles`.

### Task 3: Merging without ghosts

**Files:** `Merger.kt`, `NoiseModel.kt`, `MergerTest.kt`, `NoiseModelTest.kt`.

**Interfaces, produced:**

```kotlin
class NoiseModel(val levels: FloatArray) { fun at(luma: Int): Float; companion object { fun estimate(picture: YuvPicture): NoiseModel } }
fun sharpness(picture: YuvPicture): Double
class Merger(base: YuvPicture, noise: NoiseModel) {
    suspend fun add(other: YuvPicture, shifts: TileShifts)
    suspend fun finish(): MergedPicture
    val shots: Int
}
class MergedPicture(val width: Int, val height: Int, val y: ShortArray, val u: ShortArray, val v: ShortArray, val support: ByteArray)   // 8.8 fixed point; support = shots per tile
```

- [ ] **Step 1: Write failing tests:**
  - 8 aligned shots bring the noise of still areas to at most 40 percent of one shot
  - shaken and slightly rotated shots reach at most 45 percent
  - a disc that moves 40 pixels per shot looks like in the base within its noise, and nothing of it shows at its other places
  - along the edge of the disc, no step between neighbouring pixels is larger than in the base
  - a shot with a completely different picture changes nothing
  - one shot alone comes out unchanged
  - the estimated noise is within 20 percent of the true one at three brightnesses
  - `sharpness` ranks a sharp shot above the same shot blurred by 2 pixels, both with noise
- [ ] **Step 2: Run.** Expected: FAIL. **Step 3: Implement:** weights fall from 1 to 0 as the difference of a tile grows from what noise explains to three times that; tiles overlap by half with a smooth window; areas with little support are smoothed lightly, colour more than brightness. **Step 4: Run.** Expected: PASS.
- [ ] **Step 5: Measure again** with `MergeSpeedTest` on the emulator against the version of Task 1. Expected: at most 1.5 times as long, otherwise improve it now.
- [ ] **Step 6: Commit** `feat: merge shots without ghosts`.

### Task 4: Brightness

**Files:** `Brightness.kt`, `BrightnessTest.kt`.

**Interfaces, produced:** `class ToneCurve(points: FloatArray) { fun toLinear(value: Int): Float }` describing the curve the camera used, and `class Brightness(merged: MergedPicture, curve: ToneCurve, gain: Float) { fun row(y: Int, argb: IntArray) }`, which gives finished pixels row by row.

- [ ] **Step 1: Write failing tests:** black stays at most 2 above black; the brightest tenth of a lamp keeps its colour and stays below white; middle tones rise by the gain within 10 percent; brighter input never gives darker output; a grey ramp shows at least 200 different values, so no bands; without noise a colour keeps its hue within 2 degrees.
- [ ] **Step 2: Run.** Expected: FAIL. **Step 3: Implement** in linear light with a shoulder for lights and a toe for black, and a gain of 1 to 4. **Step 4: Run.** Expected: PASS.
- [ ] **Step 5: Commit** `feat: brighten merged pictures gently`.

### Task 5: What the camera delivers

**Files:** Modify `CameraEngine.kt`, `Capabilities.kt`, `CapabilityReader.kt`, `StreamPlanner.kt`, `Camera2Engine.kt`, `FakeCameraEngine.kt`, `TestLens.kt` and their tests.

**Interfaces, produced:**

```kotlin
// SessionConfig gains      val forMerging: Boolean = false      photos come uncompressed, whatever the format
// StillRequest gains       val plain: Boolean = false           little smoothing and sharpening, known curve
// LensCapabilities gains   val canMerge: Boolean; val plainCurve: Boolean
// CapturedFrame gains      val curve: ToneCurvePoints?          null if the camera used its own
```

- [ ] **Step 1: Write failing JVM tests:** with `forMerging`, every plan has uncompressed photos of at most 16 megapixels, and existing plans are unchanged without it; if the camera refuses that, the plans fall back to a normal photo and `canMerge` is false for the session.
- [ ] **Step 2: Write failing device tests:** `plainShotsUseTheRequestedCurve` (skipped without support), and `mergingShotsFollowEachOther`: 8 plain shots through `captureContinuously` share ISO, shutter time and white balance.
- [ ] **Step 3: Implement.** Noise reduction and edge enhancement off or minimal, `TONEMAP_MODE_CONTRAST_CURVE` with a gamma curve where the lens has `MANUAL_POST_PROCESSING`. **Step 4: Run** both suites. Expected: PASS, and all earlier engine tests still pass.
- [ ] **Step 5: Commit** `feat: deliver plain shots for merging`.

### Task 6: When and how many

**Files:** `NightPlanner.kt`, `NightPlannerTest.kt`; modify `AppSettings.kt`, `SettingsRepository.kt` and their test.

**Interfaces, produced:**

```kotlin
enum class NightChoice { AUTO, ON, OFF }                           // core:settings; AppSettings.night = AUTO
data class NightPlan(val exposure: ManualExposure, val shots: Int, val gain: Float)
object NightPlanner {
    fun isDark(readings: CameraReadings, wasDark: Boolean): Boolean
    fun plan(readings: CameraReadings, evStops: Float, isStill: Boolean, lens: LensCapabilities): NightPlan
}
class Steadiness { fun add(x: Float, y: Float, z: Float, timeNs: Long); fun isStill(nowNs: Long): Boolean }
```

- [ ] **Step 1: Write failing tests:** ISO 800 at 1/16 s is the limit, also as 1600 at 1/32 s; it stays dark until half of that; plans keep every limit of the Global Constraints for scenes from the limit down to 6 stops darker, and for lenses with less range; darker scenes never get fewer shots; brightness correction is respected; half a second of calm counts as still, one jolt does not, and no gyroscope means not still.
- [ ] **Step 2: Run.** Expected: FAIL. **Step 3: Implement. Step 4: Run.** Expected: PASS.
- [ ] **Step 5: Commit** `feat: decide when and how to take night photos`.

### Task 7: The night part of the screen

**Files:** `NightController.kt`, `NightShots.kt`, `NightView.kt`, `strings_night.xml`, `ic_moon.xml`; modify `CaptureViewModel.kt`, `CaptureContent.kt`, `CaptureScreen.kt`, `ShotContext.kt`, `Fakes.kt`. Tests `NightControllerTest.kt`, `NightViewTest.kt` (device).

**Interfaces, produced:** `NightState(available, active, progress: Float?)`; `NightActions { onNight(choice); onGyroscope(x, y, z, timeNs) }`; `NightController.takesOver(settings)`, `run(settings)`, `stop()` like `SeriesController`; `CaptureActions` gains `night`.

- [ ] **Step 1: Write failing controller tests:**
  - Auto lights up only after one second of darkness, and the camera restarts at most once for that
  - On, Off, flash On, Always lit, another mode, a lens without support and a request from another app each behave as the spec says
  - the plan's exposure, a fixed focus and white balance reach the engine, and everything returns afterwards
  - stopping, leaving, a lost camera, critical heat and strong movement after two shots each save one photo from two shots
  - no shot at all, a merge that fails and too little memory save an ordinary photo or report that none could be taken, as fits
  - a second press while the first photo is still merging takes a second photo; with three waiting, the shutter shows busy
  - the file carries the added-up exposure time and the time of the press, and nothing when Private
- [ ] **Step 2: Write failing screen tests:** the moon has a label with its state; six buttons fit in the top row on 320 dp with the largest text; the ring and "Hold still" appear and TalkBack announces them; nothing else moves.
- [ ] **Step 3: Run.** Expected: FAIL. **Step 4: Implement.** Merging runs in the saver's scope, not the screen's. **Step 5: Run.** Expected: PASS.
- [ ] **Step 6: Commit** `feat: add night mode to the camera`.

### Task 8: The whole way on the emulator

**Files:** Create device test `NightPhotoTest.kt` in `feature/capture`; modify `SoakTest.kt`.

- [ ] **Step 1: Write `NightPhotoTest`** with drawn dark shots through the real merge, encoder and saver, for every format, with auto-level on and off. The saved file must have at most 45 percent of the noise of one shot.
- [ ] **Step 2: Extend `SoakTest`:** 20 night photos in a row give 20 readable files, with On set in the menu.
- [ ] **Step 3: Use it by hand** in the real app: Auto, On, Off, stopping, leaving, a kill during merging, heat. Look at the screens in all positions.
- [ ] **Step 4: Run the complete check** at both screen sizes and push for CI. Expected: PASS.
- [ ] **Step 5: Commit** `test: check night photos from the button to the file`.

### Task 9: Real darkness

**Files:** Create device test `RecordShotsTest.kt` (on request only) and JVM test `RealShotsTest.kt` (skipped without its folder); modify constants found to be off.

- [ ] **Step 1: Record with the owner:** one series held in the hand, one with someone walking through, one lying still, each with a normal photo for comparison. Copy them to a folder outside the repository, and remove them from the phone.
- [ ] **Step 2: Merge them on the computer,** show the owner before and after, and tune noise limits, gain and smoothing. Every change keeps the tests of Tasks 2 to 4 passing.
- [ ] **Step 3: Repeat** until the owner finds the night photo clearly better, or says what is missing.
- [ ] **Step 4: Commit** `feat: tune night mode with real shots`.

### Task 10: Acceptance

**Files:** Modify `README.md`, `docs/testing/release-checklist.md`, `docs/devices/oneplus-10r.md`.

- [ ] **Step 1: One review of the whole branch** by a fresh reviewer, then one round of fixes, each with a test that failed first.
- [ ] **Step 2: Update** the README and the checklist.
- [ ] **Step 3: On the phone,** with the owner's yes: night photos in the hand and lying still, the speed from the last shot to the saved file, and whether quick snapshots in the dark feel right with Auto.
- [ ] **Step 4: Run the complete check and CI.** Expected: PASS.
- [ ] **Step 5: Commit** `docs: record the night mode checks`, then ask the owner about merging.
