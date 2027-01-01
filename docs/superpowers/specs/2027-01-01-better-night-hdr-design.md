# Better Night and HDR: design

Covers part 6d of the overall plan. It builds on `2026-12-31-night-mode-design.md`, `2026-12-31-hdr-design.md` and `2027-01-01-panorama-design.md`, whose rules still apply unless this file changes them. Status: approved 2027-01-01.

## Outcome

Auto takes HDR where a person would want it. Night photos have no ghosts when the phone lies still, and in the hand they are not darker than an ordinary photo. HDR photos look less dark in the middle tones. Lamps leave no bands where the camera can tell that there are lamps.

Four of these are faults found with realistic scenes on the emulator. Their causes were confirmed by computing the same scenes through the app's own merging code. The numbers below come from there and do not predict a particular phone.

### Not in this spec

- **One much darker extra shot for HDR.** After the 3 stops of today, only 0 to 3 percent of the test scenes is still white. It would be the largest part of all and would reverse the decision for equally dark shots. To be looked at again with real photos against the sun.
- **More than 15 shots**, which would need coarser sums, and photos from before the press, which would need too much memory.
- **A shorter wait before the shots.** Built and measured, it saves at most one preview picture, 0.07 seconds or less, and would need much state in the engine.
- **Another way to damp Auto.** Separate limits for on and off and several readings in a row exist already.

## 1. Auto finds strong contrast

- Strong contrast also counts when at least 5 percent of the picture is blown out, however little of it is dark. The rule of today, 2 percent blown out and 15 percent very dark, stays beside it.
- It ends when less than 2.5 percent is blown out and the rule of today has ended too. The delays stay as they are.
- Of 90 views that are not dark, this finds 13 instead of 4, including both that were missed, and no ordinary street view.
- **Price:** a dull white sky may also bring HDR, where it gains little.

## 2. No ghosts when the phone lies still

The ghost is in the base shot itself: somebody who walks through a long exposure is half transparent there, and the base alone counts where something moved.

- When the phone lies still, the majority decides for each small block of the picture. A shot that disagrees with the base there starts a second group, later shots join the group they agree with, and the larger group is used. At a tie, the base stays.
- Passers-by vanish. Somebody who stays for most of the shots remains.
- With fewer than three shots, everything stays as it is today.
- A shot that differs from the base in more than a quarter of the picture takes no part in this, as when a car's headlights pass. If the base is the odd one, everything stays as it is today. So does somebody close to the phone who fills more than about a sixth to a quarter of the base.
- At most a quarter of the picture can be in dispute at once, which takes about 15 MB at 12.6 megapixels and 18 MB at 16. Further blocks follow the rule of today. If memory for it is missing, the whole picture does.
- The change between groups is gradual, as between other areas.
- In the hand nothing changes, because the shots are short and people are solid in them.

## 3. Night in the hand is bright enough

- The limit of 4 times applies only to the extra brightness that night mode adds. The light that is missing because shots in the hand are short is always made up for. Both together stay within the 12 times that the night design allows.
- In the darkest test scene, middle tones go from 0.4 stops darker than the ordinary photo to 0.3 stops brighter.
- **Price:** more visible noise than now, though the shots together hold about three times the light of the ordinary photo.
- The brightness curve stays, because the owner chose the limits by eye with it.

## 4. Brighter middle tones in HDR

- The curve that lifts dark areas bends later: its limit goes from 0.35 to 0.55 of white.
- This recovers about a quarter of the loss. Middle tones are then 0.16 to 0.20 stops too dark instead of 0.23 to 0.29.
- **Price:** about a sixth less fine texture in windows and skies. No curve gives both; one that keeps middle tones exactly turns bright windows white again.
- The owner sees the same scenes with both limits before this part is merged and decides by eye.

## 5. Up to 6 seconds in the hand

- The longest total for Night in the hand goes from 3 to 6 seconds. The number of shots stays at 6 to 15 and each at 1/15 s at most.
- 15 shots are only one second of light. What takes longer is merging them while they arrive, so a slow phone now ends with fewer shots than planned. A fast phone does not take longer than today.
- Pressing again still ends the series early.

## 6. Shutter times that suit lamps

Lamps on mains pulse 100 or 120 times a second. A shutter time that is no multiple of that leaves dark bands.

- The app reads from the camera whether it sees such lamps, and which kind. If the camera reports none or cannot tell, everything stays as it is.
- Under lamps, each fixed shutter time becomes the longest multiple of 1/100 or 1/120 s that is not above the wanted one. ISO makes up for the difference.

| | Under lamps |
|---|---|
| Night | multiples of 1/100 or 1/120 s, at most 0.15 stops less light per shot in the dark. In brighter light ISO makes up for more |
| HDR | not below 1/100 or 1/120 s. If that leaves fewer whole stops, fewer are used. If not even one is left, HDR keeps the times of today |
| Panorama | 1/100 or 1/120 s instead of 1/200 s. The allowed turning speed falls with it, to about half, and "Slower" appears earlier |

## 7. The expected time

- When the next photo will be a night photo of a second or more, the button shows the expected time in whole seconds, such as "3 s", and its TalkBack label says it. It follows from the planned shots and from how long merging a shot took last time. The plan is made again at the press.

## Structure

- `core:imaging`: the majority lives in its own file beside `Merger`. `AreaBrightness` gets the new limit.
- `core:camera`: `CameraReadings` gets the kind of lamps. One shared function in plain Kotlin picks the shutter time.
- `feature:capture`: `HdrPlanner`, `ContrastWatch`, `NightPlanner`, `TurnGuide` and `MergeController` get the new rules.
- `scripts`: the scripts that show realistic scenes to the emulated camera and measure the photos move into the repository. The scene pictures and the changed camera setup stay outside.
- No new permission, library or setting.

## Testing

All testing is done on the emulator and the JVM.

- **JVM:** the shares of blown-out and dark picture measured in the scenes, and readings around the limits that must not flip. A half transparent person in 3 of 10 shots, in 6 of 10, and overlapping themselves. Memory with everything in dispute. Missing light for all exposures up to 1/3 s. Middle tones in the drawn room. Shutter times for both kinds of lamps, and a drawn series with moving bands.
- **Fake camera:** lamps reported, not reported and changing, the expected time, stopping early, leaving, a lost camera.
- **Emulator:** the realistic scenes before and after, photos compared with ordinary ones. Lamps are given to the test if the emulated camera does not report them.

## Done when

- Auto takes HDR for both scenes that it missed and stays ordinary for the street views.
- Lying still, a person who walks through leaves no visible trace in the test scenes, and one who stays for most of the shots looks as before.
- Night in the hand gives middle tones at least as bright as the ordinary photo in the darkest test scene.
- HDR middle tones in the drawn room are within a quarter of a stop of the ordinary photo up to 20 percent of white, and within 0.36 stops at 30 percent, and less than 1 percent of its window is blown out.
- Under reported lamps, every fixed shutter time is a multiple of the pulse, except where section 6 says otherwise.
- Merging a night photo with nobody moving takes no longer than now and stays within the same memory plus 18 MB.
- Everything that worked before still does, and 20 night and 20 HDR photos in a row lose none.

## What stays unknown without a phone

Whether the phone reports lamps, how many shots it merges in 6 seconds, how dark it must be for section 3 to matter, how its preview changes the shares in section 1, and how noise and ghosts look with a real sensor. The release checklist will list these.

## To look at before a public release

The same patent check as for night mode and HDR, now including the majority of shots.
