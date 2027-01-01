# Better Night and HDR Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Auto finds strong contrast, night photos lose their ghosts and are bright enough, HDR middle tones get brighter, and lamps leave no bands.

**Architecture:** The planners stay plain Kotlin and get new rules. `Merger` gets an optional second opinion for blocks that differ from the base. The engine reports the kind of lamps, and one shared function turns it into shutter times.

**Tech Stack:** Kotlin, Camera2, Compose, JUnit, the emulator with `scripts/scenes`.

**Spec:** `docs/superpowers/specs/2027-01-01-better-night-hdr-design.md`. Causes and measurements: `.superpowers/night-hdr-groundwork.md` (only on the owner's computer).

## Global Constraints

- Every source file starts with `// SPDX-License-Identifier: GPL-3.0-or-later`. No em dashes, no tool or assistant attribution.
- No new permission, library or setting. Versions only in `gradle/libs.versions.toml`.
- `core:camera` and `core:imaging` do not know each other. `core:imaging` has no Android classes.
- At most four shots are open at once, pictures have at most 16 megapixels.
- UI text lives in string resources. Every control has a label and a 48 dp target, and stays usable on 320x640 dp and with the largest text.
- Tests run on the JVM and on `emulator-5554` only, never on a phone.
- Nothing of other camera apps' code may be used.

## Order

| Lane | Tasks | Module |
|---|---|---|
| A | 1, then 2 | `core:imaging` |
| B | 3, then 4 | `feature:capture` |
| C | 5 | `core:camera` |
| D | 6 | `scripts`, `docs` |
| then, one after the other | 7, 8, 9 | `feature:capture`, whole app |

Lanes A to D run side by side, each in its own worktree. Builds take turns through `~/android-build/gradle.lock`, the emulator through `~/android-build/emulator.lock`. The lanes are joined on `better-night-hdr` before task 7.

## Review Focus

1. Somebody stands still for the first half of a night series lying still and then leaves: one clean state is shown, no mixture of both. (Task 2)
2. A walker covers different but overlapping places in the first shots, so that the first dissenting shots disagree with each other too: the background still wins. (Task 2)
3. The preview's blown-out share hovers around 5 percent: the camera must not restart again and again. (Task 4)
4. The kind of lamps changes or vanishes between the preview and the press: the values of `settle` count. (Task 7)
5. Night is chosen by hand in bright light, with shutter times shorter than one pulse of a lamp: nothing is made longer. (Tasks 5 and 7)

---

### Task 1: Brighter middle tones in HDR

Taken back on 2027-01-01: the owner compared pictures and kept the limit of 0.35 (see section 4 of the design).

**Files:**
- Modify: `core/imaging/src/main/kotlin/.../core/imaging/AreaBrightness.kt` (`CEILING`)
- Test: `core/imaging/src/test/kotlin/.../core/imaging/AreaBrightnessTest.kt`

- [ ] **Step 1: Failing test** `middle tones stay within a quarter of a stop`: a drawn room as in `the room is as bright as in an ordinary photo`, with areas that the ordinary photo shows at 0.1, 0.2 and 0.3 of white light, 3 stops. Each differs from the ordinary photo by at most 0.25 stops, measured in light with `ToneCurve.srgb()`. Extend `Room` if it has no such areas.
- [ ] **Step 2:** run `./gradlew :core:imaging:testDebugUnitTest --tests '*AreaBrightnessTest'`. Expected: this test alone fails.
- [ ] **Step 3:** `CEILING = 0.55f`, with the measured price in its comment.
- [ ] **Step 4:** the whole class passes, with no other limit changed.
- [ ] **Step 5:** commit `fix: keep middle tones of HDR photos brighter`.

### Task 2: The majority decides

Taken out on 2027-01-02: it was built and measured, and the owner decided to leave it out of this step (see "Not in this spec" of the design).

**Files:**
- Create: `core/imaging/src/main/kotlin/.../core/imaging/Rivals.kt`
- Modify: `core/imaging/src/main/kotlin/.../core/imaging/Merger.kt`
- Test: `core/imaging/src/test/kotlin/.../core/imaging/MajorityTest.kt`; `Scenes` in `testFixtures` may get half transparent discs

**Interfaces:**
- Produces: `Merger(base, pyramid, majority: Boolean = false, copy = ...)`. Everything else of `Merger` stays as it is.
- `internal class Rivals(blocks: Int, most: Int)`: the second group of each block in dispute, with its sums of brightness and colour, weight and number of shots. Memory is taken in portions, only when needed, for at most a quarter of all blocks.

**Rules:**
- A shot disagrees with a block if its trust there is below half. With no second group, it starts one. If it agrees with the average of the group, judged like a shot against the base, it joins.
- If it agrees with neither, the group loses one vote, and at zero votes the shot replaces it. So a background seen by most shots is found even if the first dissenting shots differ from each other.
- At the end, the group wins a block if more shots are in it than agree with the base, the base itself included. At a tie, the base wins.
- Between blocks that the group won and others, the picture changes gradually, as `addRow` does for trust. `support` counts the shots of the group that is shown, so that smoothing works as before.
- If no portion of memory is left or can be had, the block follows the rule of today.

- [ ] **Step 1: Failing tests** in `MajorityTest`, 10 noisy shots each, `majority = true`:
  - `somebody faint in three of ten shots leaves no trace`: a disc of half strength in the base and two others, at other places. Everywhere, the picture differs from the clean scene by at most what it differs without the disc, plus 2 levels.
  - `somebody in six of ten shots stays`: the disc looks like in the base.
  - `half and half shows the base`.
  - `places that overlap from shot to shot are cleared too`: the disc moves by half its radius per shot in shots 1 to 4.
  - `somebody who leaves halfway is there or gone, not both`: no block lies more than 2 levels outside both clean states, apart from a rim of one block.
  - `no seam where groups meet`: on a smooth area, neighbouring pixels across a border differ by at most 2 levels more than elsewhere.
  - `with everything in dispute, no more than a quarter is kept`: all shots differ from the base. It finishes, and blocks beyond the limit look like the base.
  - `without memory for it, the base stays`: taking memory fails through a test hook like `copy`.
  - `without majority nothing changes`: the same result as before, byte by byte.
- [ ] **Step 2:** run `--tests '*MajorityTest'`. Expected: the tests for clearing fail because of the ghost, after the parameter has been added without effect.
- [ ] **Step 3:** implement `Rivals` and its use in `Merger`.
- [ ] **Step 4:** the whole module passes. With nobody moving, `add` and `finish` take at most 10 percent longer with `majority = true` than without, best of three, 12.6 megapixels, 12 shots. Report the numbers, do not assert them.
- [ ] **Step 5:** commit `feat: let most shots decide where something moved`.

### Task 3: Night in the hand, bright enough and up to 6 seconds

**Files:**
- Modify: `feature/capture/src/main/kotlin/.../feature/capture/NightPlanner.kt`, `MergeController.kt` (`HELD_LIMIT`)
- Test: `NightPlannerTest.kt`, `MergeControllerTest.kt`

**Rules:** in the hand, `gain = (missing * 2^depth)`, at most `HELD_GAIN` (12), where `missing = needed / given`. Lying still, the limit of 4 stays. `mostGain` stays at least `gain`. `HELD_TOTAL_NS` and `HELD_LIMIT` become 6 s.

- [ ] **Step 1: Failing tests:**
  - `light missing in the hand is made up for`: at the lens's highest ISO (1600) with shutters of 1/15, 1/8, 1/4 and 1/3 s, light given times gain is at least what automatic exposure had.
  - At ISO 1600 and 0.3 s, `gain` is 9 within 0.1.
  - `every plan keeps the limits of time and lens`: gain up to 12 in the hand and 4 lying still, total up to 6 s in the hand.
  - Controller: with shots arriving every 0.5 s, 12 shots in the hand are all used. With shots every second, it ends after 6 s.
- [ ] **Step 2:** run both classes. Expected: the new and changed tests fail.
- [ ] **Step 3:** implement. **Step 4:** the module's unit tests pass. **Step 5:** commit `fix: make up for all the light that short night shots miss`.

### Task 4: Auto finds strong contrast

**Files:**
- Modify: `HdrPlanner.kt` (`isStrong`), and `ContrastWatch.kt` only if a test needs it
- Test: `HdrPlannerTest.kt`, `ContrastWatchTest.kt`

**Rules:** strong begins at `blown >= 0.05`, or at `blown >= 0.02 && dark >= 0.15`. It goes on while `blown > 0.025`, or while `blown > 0.01 && dark > 0.075`.

- [ ] **Step 1: Failing tests:**
  - Shares measured in real scenes, as (blown, dark): alley (0.10, 0.045) and sunwall (0.22, 0.07) are strong, a street (0.02, 0.045) is not.
  - After strong, (0.03, 0.0) stays strong and (0.02, 0.05) does not.
  - `ContrastWatchTest`: readings that alternate between 0.04 and 0.06 for a minute change the answer at most once.
- [ ] **Step 2:** see them fail. **Step 3:** implement. **Step 4:** the module's unit tests pass. **Step 5:** commit `fix: let bright windows and skies alone bring HDR`.

### Task 5: Lamps, and one wait less

**Files:**
- Create: `core/camera/src/main/kotlin/.../core/camera/Lamps.kt`
- Modify: `ManualControls.kt` (`CameraReadings`), `camera2/Camera2Engine.kt` (`readingsOf`, `settle`, `startSeries`)
- Test: `core/camera/src/test/.../LampsTest.kt`, `core/camera/src/androidTest/.../Camera2EngineTest.kt`

**Interfaces:**
- Produces: `enum class Lamps(val pulseNs: Long) { HZ_50(10_000_000), HZ_60(8_333_333) }`
- Produces: `fun Lamps?.longestWithin(shutterNs: Long): Long`: the largest multiple of `pulseNs` that is not above `shutterNs`. Returns `shutterNs` itself without lamps or if it is shorter than one pulse.
- Produces: `CameraReadings(iso, shutterNs, focusDioptres, lamps: Lamps? = null)`, from `STATISTICS_SCENE_FLICKER`.

- [ ] **Step 1: Failing tests** for `longestWithin`: 1/15 s gives 60 ms at 50 Hz and 8 pulses at 60 Hz; 1 s gives 100 and 120 pulses; 10 ms stays 10 ms at 50 Hz; 5 ms and null lamps stay unchanged. A drawn series with pulsing light, where each line sees the average over its own shutter time: at 1/200 s lines differ by more than 50 percent, with `longestWithin(1/15 s)` by less than 1 percent.
- [ ] **Step 2:** see them fail. **Step 3:** implement both.
- [ ] **Step 4: The second wait.** `settle` remembers the frame in which the lens was at rest and where. `startSeries` counts that as arrived if the wanted distance is the same and the preview was not changed since. Everything else waits as before. Device test: after `settle`, `captureContinuously` with the distance just read delivers its first shot, and with another distance the lens still arrives before the first shot. Log the time saved.
- [ ] **Step 5:** unit tests of the module and `Camera2EngineTest` on the emulator pass. Commit in two parts: `feat: tell which lamps the camera sees`, `perf: do not wait twice for a lens at rest`.

### Task 6: Realistic scenes in the repository

**Files:**
- Create: `scripts/scenes/` from `~/android-build/real-scenes/scripts` (without `old` and `__pycache__`)
- Modify: `docs/devices/emulator.md`, `CLAUDE.md` (the line on emulator recipes)

- [ ] **Step 1:** copy the scripts. Folders come from the environment variable `SCENES` (usual value `~/android-build/real-scenes`) and the SDK from `ANDROID_HOME`. No path of one computer, no user name.
- [ ] **Step 2:** `fetch.py` keeps checking the pictures. The pictures are CC0 and stay outside the repository.
- [ ] **Step 3:** describe in `emulator.md`: what the scripts need, show, turn, judge and walk, that they fit one system image only and change the running emulator, and what is real, a model or a guess.
- [ ] **Step 4:** from a freshly started emulator, `scene.py show alley 0`, `judge.sh alley alley 0 HDR` and `scene.py off` work from the new place, and the usual camera is back.
- [ ] **Step 5:** keep the results of `judge.sh` with the app of `main` for alley 0, alley 135, hotel 0 and night 160, and of `walk.sh night night -135 Night 0 1 1.4 1.8`, in `$SCENES/before`. Commit `test: show realistic scenes to the emulated camera`.

### Task 7: Planners that suit lamps

**Files:**
- Modify: `NightPlanner.kt`, `HdrPlanner.kt`, `TurnGuide.kt` (`TurnPlanner`)
- Test: `NightPlannerTest.kt`, `HdrPlannerTest.kt`, `TurnGuideTest.kt`, `MergeControllerTest.kt`, `PanoramaControllerTest.kt`

**Interfaces:** consumes `Lamps?.longestWithin` and `CameraReadings.lamps` of task 5. The readings are those that `settle` returns.

**Rules:**
- Night: the shutter becomes `lamps.longestWithin(shutter)`, and ISO, number of shots and gain follow from it.
- HDR: of the stops from `wanted` down to `fewest`, the first that an allowed ISO reaches with a whole number of pulses, not longer than the usual shutter. If none does, the plan is the one of today.
- Panorama: the short shutter is one pulse instead of 1/200 s. A result in between becomes `longestWithin`, with more ISO. Where the lens has no more ISO, the next longer multiple is used, so that photos stay as bright as the preview. A usual shutter shorter than a pulse stays. `fastest` follows by itself.

- [ ] **Step 1: Failing tests:** for both kinds of lamps and automatic exposures from 1/2000 s at ISO 100 to 1/8 s at ISO 1600, every shutter is a whole number of pulses or the same as without lamps, with the reason asserted. Night loses at most 0.15 stops per shot, and light times gain stays. HDR at 1/50 s and ISO 400 with 3 stops wanted gets 1/100 s, ISO 100, 3 stops. HDR at 1/100 s and ISO 100 is as today. A panorama at 1/50 s and ISO 100 gets 1/100 s and ISO 200, and `fastest` is half of that at 1/200 s. Without lamps, every plan equals the one of today.
- [ ] **Step 2:** a controller test each for merging and panorama: lamps in the preview but none in `settle`, and the other way round. What `settle` says counts.
- [ ] **Step 3:** see them fail, implement, the module passes.
- [ ] **Step 4:** correct the line on lamps in `docs/testing/release-checklist.md`. Commit `feat: use shutter times that suit lamps`.

### Task 8: No ghosts lying still, and the expected time

On 2027-01-02 the part about ghosts was taken out again with task 2: no majority is asked for. The expected time stays.

**Files:**
- Modify: `MergedShots.kt`, `MergeController.kt`, `MergeView.kt`, `res/values/strings_merge.xml`, and `ChoiceMenu` if it cannot show a short text with its icon
- Test: `MergeControllerTest.kt`, `MergeViewTest.kt`, `MergedPhotoTest.kt`

**Interfaces:**
- `ShotMerge.begin(majority: Boolean = false)`, handed on to `Merger` of task 2. True only for Night while the phone lies still.
- `MergeState.seconds: Int? = null`: only for Night, if it is at least 1 after rounding.

**Rules:** the expected time is `shots * max(shutter, time per shot of the last night photo)`, at most the limit. The time per shot runs from the first to the last merged shot and is kept while the app runs. Before the first night photo, the shutter alone counts. The plan is made again at the press.

- [ ] **Step 1: Failing tests:** Night lying still asks for the majority; Night in the hand, HDR and a phone without a gyroscope do not. The time for a given plan, after a slow series, when the phone is put down, in HDR (none), under one second (none). View: the button shows "3 s", its label ends with "It takes about 3 seconds.", with plurals, and the button stays 48 dp and inside the row on a small screen with the largest text.
- [ ] **Step 2:** see them fail, implement, unit tests and the device tests of the module pass at both screen sizes.
- [ ] **Step 3:** commit in two parts: `feat: clear passers-by from night photos taken lying still`, `feat: show how long a night photo will take`.

### Task 9: The whole way, and what it looks like

**Files:**
- Modify: `docs/testing/release-checklist.md`, `README.md` if it says something that is no longer true, `CLAUDE.md` (architecture lines on merging and lamps)

- [ ] **Step 1:** repeat all runs of task 6, step 5 with the new app, in `$SCENES/after`. Check against "Done when": Auto takes HDR for alley 0 and alley 135 and not for street 45 and alley -90; no visible trace of the walker at all four starts; middle tones of night 160 not darker than in the ordinary photo.
- [ ] **Step 2:** one sheet each for the owner: HDR before and after for alley, sunwall and hotel; night 160 before and after; the walker before and after. Same size, named, side by side.
- [ ] **Step 3:** 20 Night and 20 HDR photos in a row (`SoakTest`), none lost. Memory and time of a night photo against `main`.
- [ ] **Step 4:** add to the checklist what stays unknown without a phone, as listed in the spec. Commit `docs: say what only a phone can show about better Night and HDR`.
- [ ] **Step 5:** the complete check: lint, all unit tests, all device tests, and `:app` and `:feature:capture` again at 320x640.

**Before merging:** the owner sees the sheets of step 2 and decides about the HDR curve.
