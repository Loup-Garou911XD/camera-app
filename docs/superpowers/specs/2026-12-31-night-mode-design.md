# Night mode: design

Covers part 6a of the overall plan. HDR (6b) and panorama (6c) follow later and reuse the alignment built here. It builds on the two earlier designs in this folder, whose rules still apply unless this file changes them. Status: approved 2026-12-31.

## Outcome

In the dark, one press gives a photo that is clearly brighter and cleaner than a normal one, without any settings to learn. Hiding faces (step 4) is skipped for now by the owner's decision.

**Decided with the project owner:**
- The app merges the camera's finished pictures itself. Merging RAW data may come later on the same base.
- The phone maker's own night mode is not used.

### Not in this spec

HDR for bright scenes, panorama, RAW output from night photos, night video, sharp stars, and removing the blur of people who move.

## Using it

- A moon button in the top row of Photo mode, with Auto, On and Off. The choice is remembered. Auto is the default.
- With Auto, the moon lights up when the scene is dark, and the next photo is a night photo. A menu entry turns it off. It has a label for TalkBack that says whether it will be used.
- After the press, a ring fills while the shots are taken, with the words "Hold still". The preview stands still meanwhile. Pressing again ends the series early.
- Holding the phone takes 1 to 3 seconds. If it lies still or stands on a tripod, it takes up to 10 seconds.
- Then the camera is ready again. Merging goes on in the background, and the photo appears as the last shot when it is done.
- The timer, volume keys, headset button, zoom, tap to focus, brightness, auto-level, formats, privacy levels and the lock screen work as for any photo.

### When it is offered

- Only in Photo mode, on lenses with `manualSensor` and uncompressed pictures. Elsewhere the button is hidden.
- Not when another app asks for a photo, because it expects one quickly.
- Flash On and Always lit win over Night. Night wins over automatic flash, which would light only what is near.
- It counts as dark when the automatic exposure needs more than ISO 800 at 1/16 s, or the same light in another combination. It counts as bright again at half of that, so the button does not flicker.

## Taking the shots

| | In the hand | Lying still or on a tripod |
|---|---|---|
| Longest single shot | 1/15 s | 1 s |
| Number of shots | 6 to 15 | 6 to 15 |
| Longest total, from the first shot | 3 s | 10 s |

- The gyroscope decides which column applies, over the half second before the press. Without a gyroscope, the phone counts as held in the hand.
- All shots share one exposure, focus and white balance, which are fixed when the shutter is pressed. The darker the scene, the more shots.
- The camera is asked for as little smoothing and sharpening as it allows, and for a simple brightness curve that the merge can undo. Cameras that cannot do this give their usual pictures, and the merge works with those.
- The engine uses `captureContinuously`, which exists already.
- If the phone moves strongly, the camera is lost, the user stops or leaves the app, or it gets critically hot, the shots so far are used. One shot is enough for a photo.

## Merging

1. **Base:** the sharpest of the first three shots.
2. **Alignment:** every other shot is compared with the base in small tiles, from a coarse to a fine copy of the picture, to at least half a pixel. Small rotations are covered because each tile moves by itself.
3. **Averaging:** a tile counts fully if it differs from the base only as much as noise explains. The more it differs, the less it counts. Where something moved, only the base remains, so there are no ghosts. The change between areas is gradual.
4. **Noise that is left:** areas that rest on few shots are smoothed lightly, colour more than brightness, so that they do not stand out.
5. **Brightness:** the picture is brightened by a smooth curve that keeps black dark and lights unclipped. The result should look like the scene at night, not like day. If the picture is still very dark, it is brightened further, in the deepest darkness up to 12 times in the hand and 28 times lying still. The owner chose these limits from real shots. The more it is brightened, the earlier the curve bends, so that lamps keep their shape.

- Shots are merged as they arrive, so that no more than four are in memory. Sums are kept with 16 bits.
- Pictures above 16 megapixels use the lens's next smaller size.
- If merging fails or memory runs out, the base shot is saved as an ordinary photo, and the app says so.
- Merging runs outside the screen, so leaving the app does not lose the photo. It takes the room of two waiting saves, so one can wait while the next is taken. If memory runs out in the last step, the photo is saved without the final smoothing.

## Details in the file

Standard photos carry the ISO, the added-up exposure time and the time of the press. Private photos carry nothing, as always.

## Structure

- New module `core:imaging`: alignment, merging and brightness in plain Kotlin on plain arrays and buffers, without Android classes, so that everything runs in JVM tests.
- `core:camera`: a capture option for unprocessed pictures, and a check for whether the camera can do it.
- `core:media`: `PhotoJob` accepts a merged picture.
- `feature:capture`: its own controller, actions, composables and strings file behind `ShotContext`, like the three Pro parts.

**Speed comes first.** Before anything else is built, a rough version of the merge is measured on the test phone with full-size pictures. The target is at most 4 seconds after the last shot, for 12 shots of 12.6 megapixels. If plain Kotlin on all cores cannot reach it, the owner decides between the graphics chip (OpenGL ES, no new tools) and C++ (needs the Android NDK installed).

## Testing

- **Drawn scenes** with known noise, hand shake, rotation and moving objects, compared with the clean original. These run on the JVM.
- **Fake camera:** Auto, On and Off, stopping early, leaving, a lost camera, heat, flash and external requests.
- **Emulator:** the whole way from the button to the file, at both screen sizes.
- **Phone:** one series of real dark shots, taken once with the owner's agreement and kept outside the repository, serves every later comparison. At the end, night photos next to normal ones, held and on a tripod.

## Done when

- With 8 aligned shots, noise in still areas falls to at most 40 percent of a single shot. Perfect averaging would give 35 percent.
- Known shifts and small rotations are found to within half a pixel.
- A moving object looks like in the base shot, with no second outline.
- In the owner's judgement, night photos from the OnePlus 10R are clearly better than normal ones.
- The speed target is met, 20 night photos in a row lose none, and everything that worked before still does.

## To look at before a public release

The method follows published research. Google holds patents on parts of similar methods, so this needs a proper check before the app is offered to the public.
