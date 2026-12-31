# HDR: design

Covers part 6b of the overall plan. Panorama (6c) follows later. It builds on `2026-12-31-night-mode-design.md`, whose rules still apply unless this file changes them. Status: approved 2026-12-31.

## Outcome

A scene with very bright and very dark parts, such as a room with a sunny window, comes out in one photo with detail in both. It looks natural: bright parts stay the brightest, dark parts are lifted moderately, and edges have no light rims.

**Decided with the project owner:**
- Several equally dark shots are merged, and the result is brightened where needed. This reuses the merging built for night mode and keeps moving people clean.
- Auto is the default.
- All testing is done on the emulator and with drawn scenes.

### Not in this spec

Shots of different brightness in one photo, the phone maker's own HDR, Ultra HDR files for HDR screens, HDR video and preview, RAW output, and HDR in Pro.

## Using it

- Night and HDR share one button in the top row of Photo mode, because a seventh button does not fit on a small screen. Its menu has **Auto, Night, HDR and Off**. A choice of On made for night mode becomes Night.
- With Auto, the app decides by the scene: the moon lights up in the dark, the letters HDR in strong contrast, and otherwise neither. The label for TalkBack says what the next photo will be.
- One press takes all shots, usually in less than half a second. The ring and "Hold still" appear only if it takes longer than that.
- Then the camera is ready again, and the photo appears when it is merged and saved, as with night photos.
- Timer, volume keys, headset button, zoom, tap to focus, brightness, auto-level, formats, privacy levels and the lock screen work as for any photo.

### When it is offered

- Under the same conditions as night mode: Photo mode, a lens with manual exposure and uncompressed pictures, and no other app waiting for the photo.
- In the dark, Night wins over HDR in Auto. Flash On and Always lit switch both off, and HDR in strong contrast wins over automatic flash.

### What counts as strong contrast

- The app looks at the small live pictures about twice a second. They stay in memory for that moment only and are never saved.
- Strong contrast means that at least 2 percent of the picture is blown out while at least 15 percent is very dark. It ends when either share has fallen to half of that.
- As with the moon, this must hold for a second before anything changes, because the camera restarts briefly to deliver other pictures. After a change by contrast, the next one waits at least 5 seconds.
- If a camera cannot deliver live pictures next to the photo, Auto does without HDR. Choosing HDR by hand still works.
- These numbers are starting values, set with drawn scenes.

## Taking the shots

| Blown-out share in the live picture | Darker than the automatic exposure by | Shots |
|---|---|---|
| Less than 5 percent, or unknown | 1 stop | 4 |
| 5 to 10 percent | 2 stops | 6 |
| More than 10 percent | 3 stops | 8 |

- The sensor's sensitivity (ISO) is lowered first, then the shutter time gets shorter.
- All shots share one exposure, focus and white balance. They are fixed after the shutter is pressed, once focus and exposure have come to rest as before an ordinary photo.
- A tapped point still counts when HDR restarts the camera.
- They end after 2 seconds at the latest. Stopping, leaving, losing the camera, strong movement and critical heat are handled as in night mode: the shots so far are used, and one is enough.

## From the shots to the photo

1. **Merging** as in night mode: the sharpest of the first three shots is the base, the others are aligned to it, and what moved comes from the base alone.
2. **Light map:** a small, smooth copy of the picture tells how bright each area is. It follows strong edges, so that a dark wall next to a bright window counts as dark right up to the edge.
3. **Brightening by area:** first the whole picture is brightened until its brightest part is almost white, at most by the stops that the shots were darker. Then dark areas are lifted back to what the automatic exposure would have shown, at most by the stops that the shots were darker. Bright areas keep their detail. In between, the change is gradual, and a brighter area never becomes darker than a dark one next to it.
4. **Colour:** all three colours of a pixel are brightened by the same factor, so hues stay as they are.

If memory runs out, the same fallbacks apply as in night mode.

## Measured first

The camera's finished pictures have 256 brightness levels, and few of them describe the dark parts of a dark shot. Before anything else is built, drawn scenes show whether smooth dark areas get visible steps after merging and brightening by 1, 2 and 3 stops, with much, little and no noise. If 3 stops are not good enough, the limit is lowered to 2. If 2 are not either, work stops and the owner decides again between this way and shots of different brightness.

## Structure

- `core:imaging`: a new `LightMap` and `AreaBrightness` in plain Kotlin next to `Brightness`. `Aligner` and `Merger` stay as they are.
- `core:settings`: the choice for night photos gets the value HDR. Saved settings are kept.
- `feature:capture`: `HdrPlanner` for the exposure and number of shots, and `ContrastWatch` for Auto. What night mode and HDR share when taking shots moves out of `NightController`, so that it exists only once.
- `core:camera` and `core:media`: no changes expected.

## Testing

- **Drawn scenes** on the JVM: a dark room with a bright window, a person walking in front of it, a lamp, a smooth dark wall, a scene with little contrast.
- **Fake camera:** the choices, Auto with its delays, night against HDR, flash, stopping early, leaving, a lost camera, too little memory.
- **Emulator:** from the button to the file at both screen sizes, with contrast made by our own films through the live picture where the camera allows it, and otherwise given to the test. TalkBack labels and the largest text are checked as before.

## Done when

- In the drawn room, less than 1 percent of the window is blown out, where an ordinary photo loses all of it.
- Dark areas come within half a stop of the ordinary photo, with no more noise than it has.
- Next to a sharp edge, brightness strays by at most 8 of 255 levels from the area around it.
- A smooth dark wall shows no step of more than 2 levels.
- A person walking through has one outline.
- A scene with little contrast looks like the ordinary photo, within a quarter of a stop.
- 20 HDR photos in a row lose none, saving takes no longer than for a night photo with as many shots, and everything that worked before still does.

## What stays unknown without a phone

How it looks with a real sensor and lens, how often Auto is right in daily life, how visible the camera's restart is, and the speed on the phone. The release checklist will list these.

## To look at before a public release

Taking several dark shots and brightening them by area resembles published methods on which Google holds patents. This belongs to the same check as night mode.
