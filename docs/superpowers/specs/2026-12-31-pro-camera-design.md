# Pro camera: design

Covers step 3 of the overall plan, in three parts: manual controls and RAW (3a), live aids and auto-level (3b), bracketing, star trails and the headset shutter (3c). It builds on `2026-12-29-foundation-everyday-camera-design.md`, whose rules still apply unless this file changes them. Status: approved 2026-12-31.

## Outcome

Full control over a photo for people who want it, in a fourth mode called Pro. Scan, Photo and Video keep the controls they have now.

**Decided with the project owner:**
- One design for all three parts. A shared base is built first, then three agents work on separate parts at the same time.
- Live aids run on an extra stream. If a phone refuses that stream together with RAW and a photo, the aids are hidden for that combination and the app says why.
- Voice shutter is left out, because the microphone would have to listen the whole time the camera is open.

### Not in this spec

Manual controls for video, merging bracketed photos and lining up star shots (step 6), RAW bursts, colour profiles or LUTs, saved Pro presets, Bluetooth headset buttons, and Pro photos for other apps.

## Two fixes first

- A photo that was taken must be kept even if releasing the focus lock fails afterwards.
- `startRecording` must report an `IllegalStateException` as a failed recording.

## Pro mode

- Offered only on lenses with `manualSensor`. On other lenses the mode is not shown, and a lens switch from Pro falls back to Photo. It is offered from the launcher and on the lock screen, with the same unlock rules as Photo.
- One dial panel, opened by a button and closed the same way or by dragging. A row of tabs picks what the dial changes: brightness, ISO, shutter, focus, white balance. Each has an Auto button. Every value can also be changed with plus and minus buttons, for TalkBack.
- Dial values last until the app is closed. A new start begins with everything on Auto. Changing lens keeps the values, limited to what the new lens allows.
- The RAW choice, the aids and the bracketing setup are remembered.
- On the lock screen, the RAW choice needs an unlock, like the privacy level, because RAW files reveal more.
- During a series or an exposure of 1 s or longer, choices that would restart the camera are not offered.

### Manual values

| Control | Range | Behaviour |
|---|---|---|
| ISO | What the lens reports | Setting ISO or shutter makes both manual. The other starts at the value the camera last used. |
| Shutter | What the lens reports, with no limit of our own | Steps of 1/3 stop, shown as 1/125 or 2 s. |
| Brightness | As in Photo | Available only while ISO and shutter are on Auto. |
| Focus | From the closest distance to far away | Hidden on fixed-focus lenses. Shown as a scale from near to far, because most phones do not report exact distances. |
| White balance | Auto, lock, presets, 2,000 to 10,000 K | The temperature slider needs `MANUAL_POST_PROCESSING`. Presets come from the lens. |

- **Long exposures:** the preview never uses a shutter time above 1/10 s, and makes up for it with a higher ISO where it can. It can therefore look darker than the photo. The screen shows the real shutter time, and a countdown while the photo is exposed.
- **Waiting for a photo:** the time limit is the shutter time plus 10 seconds, instead of a fixed 10 seconds. Leaving the app during a long exposure waits for at most 10 seconds; after that the photo is given up and a message says so on return.
- **Flash:** with manual exposure, automatic flash is not offered. Off, on and always lit are.
- **Tap to focus** still works while focus is on Auto. While focus is manual, a tap does nothing.

## RAW

- Choices: photo, RAW and photo, RAW only. Hidden on lenses without RAW. The default is photo.
- Files are DNG, written with Android's `DngCreator` from the RAW picture and its own capture result.
- RAW always holds the full sensor picture. Zoom does not crop it, and the app says so when zoomed in.
- RAW and photo share one name and are saved as two files. If one of them fails, the other is kept and the message names what is missing.
- RAW pictures take about 25 MB each in memory on the test phone. A shot counts once towards the limit of three waiting saves; the engine holds at most two RAW pictures, and the shutter waits when both are in use.

### Private RAW

A DNG cannot be opened properly without details about the sensor. The rules are:

| | Private | Standard |
|---|---|---|
| Time, place, software, description | Removed | Kept; place only if separately enabled |
| Maker and model tags | Blanked; the camera name that DNG requires becomes "DNG" | Kept |
| Colour, noise and lens data | Kept, because the file needs it | Kept |
| File name | Random ID | Date and time |

- Turning RAW on for the first time shows one sentence: the file has no time or place, but its sensor data can reveal the phone model.
- Cleaning happens in place on the finished bytes, before anything reaches shared storage. If it fails, the same "Save anyway" question as for photos appears.
- A test reads the file with an independent parser and accepts only listed tags.

## Live aids

- **Histogram:** brightness of the live picture, drawn small in a corner.
- **Peaking:** sharp edges light up. Offered on lenses with adjustable focus.
- **Zebra:** stripes over areas that are close to white.
- Each is off by default, available in Photo and Pro, and never changes the photo.
- They read a YUV stream of at most 640x480 with the same shape as the preview, at most 15 times a second. If analysis is slow, frames are skipped rather than queued. The stream is requested only while at least one aid is on.
- The overlay follows rotation, mirroring and zoom of the preview.

### Outputs together

| Setup | Outputs | Guaranteed by Android |
|---|---|---|
| Photo, no aids | Preview, photo | Yes |
| Photo with aids | Preview, live frames, photo | Yes for JPEG; for other formats only on level FULL and above |
| RAW only with aids | Preview, live frames, RAW | Yes, on lenses with RAW |
| RAW and photo | Preview, photo, RAW | Yes for JPEG, on lenses with RAW; not for other formats |
| RAW and photo with aids | All four | No: ask the camera |

HEIC, WebP and PNG normally come from uncompressed pictures. If the camera refuses those next to RAW or live frames, the engine takes a JPEG of the highest quality instead and the app converts it, as it already does on lenses without such pictures.

The engine tries the full set. If it is refused, it changes one thing at a time: first JPEG as the source, then no live frames, then the smaller preview. Only then does it report a failure. It publishes whether live frames are running, so the screen can hide the aids and say why.

## Auto-level

- A setting, off by default, for Photo and Pro. The finished photo is turned by the tilt at the moment of the shot and cropped to the largest straight picture of the same shape. It is not enlarged again.
- It acts on tilts up to 15 degrees, and does nothing when the phone points up or down too steeply to tell.
- JPEGs are decoded and encoded again at the chosen quality. The setting says so. RAW files are never changed.
- Metadata rules stay the same. If there is not enough memory to turn the photo, it is saved unturned and the app says so.

## Bracketing

- Offered in Pro: off, exposure or focus.
- **Exposure:** 3, 5 or 7 photos, in steps of 1/3, 1/2, 1 or 2 stops around the current exposure. The shutter time changes first and ISO only when the shutter reaches its limit. Shots that would fall outside the limits are left out, and the screen shows the real number beforehand.
- **Focus:** 3 to 10 photos between a near and a far point the user sets with the focus dial. Steps are even in dioptres. Exposure and white balance stay fixed for the series.
- Works with every RAW choice, with the timer, and with the volume keys. Flash is off during a series.
- Photos are taken one after another, because full-size pictures would not fit in memory together. The screen shows progress and offers Stop. Photos already taken are kept.
- Names share a base and end in `_1`, `_2` and so on. For Private photos the base is one random ID, so the files of a series can be recognised as belonging together.

## Star trails

One exposure cannot show long trails, because lenses stop at a fixed time: 32 s on the test phone's back camera. Star trails takes many long exposures directly after each other and keeps the brightest value of every pixel.

- Offered in Pro next to the bracketing choices, on lenses that allow at least 4 s. The length of each shot is the shutter time on the dial. It starts at the longest the lens allows, but at most 30 s, and can be set up to the lens's limit.
- Total time: 15 minutes, 30 minutes, 1 hour, or until Stop. Exposure, focus and white balance stay fixed. Focus starts at far away and can be changed first.
- Each exposure is requested before the one before it ends, so that gaps stay too short to see. The live preview pauses, because its frames would cause gaps. The screen shows the picture so far, the time and the number of shots.
- The result is one photo in the chosen format, saved under the usual privacy rules. Keeping the separate shots, with RAW if chosen, is an option and off by default. The app shows the space they need first.
- The picture so far is written to the app's private storage every 10 shots. After a crash or an empty battery, the next start offers to save or discard it.
- Stop, leaving the app, a lost camera, low space, a battery below 5 percent while not charging, and critical heat all end the series and save the picture so far. The message gives the reason.
- Before the start, the app checks battery, free space and heat, warns if one of them may end the series early, and suggests a tripod and a charger. The screen dims while the series runs, and a touch brightens it again.
- Bright specks from sensor noise can remain. Removing them belongs to step 6.

## Headset shutter

The button on a wired headset takes a photo, or starts and stops a clip, while the camera is on screen. It is one more choice next to the volume keys setting, on by default. A double press does nothing, and other headset buttons are left to the system.

## Engine changes

```kotlin
enum class RawChoice { OFF, WITH_PHOTO, ONLY }

data class ManualControls(
    val exposure: ManualExposure? = null,      // null means automatic
    val focusDioptres: Float? = null,
    val whiteBalance: WhiteBalance = WhiteBalance.Auto,
)
data class ManualExposure(val iso: Int, val shutterNs: Long)
sealed interface WhiteBalance { Auto; Locked; Preset(mode); Temperature(kelvin) }
```

- `SessionConfig` gains `raw: RawChoice` and `liveFrames: Boolean`. `CaptureControls` gains `manual: ManualControls`. `StillRequest` gains an optional `ManualControls` that applies to one photo, which is what bracketing uses. A new `captureContinuously(request)` returns a flow of frames with the preview paused, and queues each exposure ahead of time. Star trails uses it.
- `CapturedFrame` can carry a RAW picture, a photo, or both, each with the same capture result.
- The engine publishes the ISO, shutter time and focus distance the camera is using, at most 5 times a second, and whether live frames are running.
- `LensCapabilities` gains the ISO and shutter ranges, closest focus, white balance presets, temperature support and RAW size.
- `CaptureMode` gains `PRO`.

## Building it in parallel

The shared base holds everything two parts would otherwise both change: the fixes, the engine changes above, `PRO` mode with an empty panel, new settings with their defaults, and named places on the capture screen and in its state for each part. It ends with the complete check passing and all existing behaviour unchanged.

| Part | Owns | Must not change |
|---|---|---|
| A | Pro dial, RAW choice, DNG writing and cleaning | Engine, live aids, series |
| B | Frame analysis, overlays, auto-level | Engine, dial, DNG |
| C | Series planning and running, star trails, headset button | Engine, dial, analysis |

If a part needs a change outside what it owns, it reports that instead of making it. The parts are joined one at a time, with the complete check after each, followed by one review of everything. Device tests take turns on one emulator.

## Testing

- **Unit:** value steps and limits, preview limits for long exposures, temperature conversion, series planning, output planning with every refusal, DNG cleaning, histogram, peaking and zebra on made-up pictures, straightening angles and crop.
- **ViewModel and screen:** against the fake engine, including lens changes, refused live frames, a failed half of a pair, and stopping a series.
- **Emulator:** whatever its virtual camera supports. The base checks first which manual, focus and RAW features it reports, and lists what only the phone can prove.
- **Phone:** one session at the end, covering manual values against the saved details, a long exposure, focus near and far, DNG files opened in a RAW editor, all four outputs together, both kinds of bracketing, 15 minutes of star trails, and the headset button. The gap between long exposures is measured much earlier, at the end of the shared base.

## Done when

- Every feature above works on the OnePlus 10R, and on the emulator where it can.
- Photo, Video and Scan behave as before, and the 50 photo and 20 switch test still passes.
- The gaps between star trail shots are at most 0.5 s on the OnePlus 10R, or the spec is changed with the project owner.
- Private DNG files pass the tag test, and open in at least one RAW editor.
- 20 RAW and photo shots in a row lose no file and cause no crash.
