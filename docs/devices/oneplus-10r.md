# OnePlus 10R 5G

Primary test phone. Read over adb with `dumpsys media.camera` on 2026-12-29.

- Model CPH2423, Android 15 (API 35), MediaTek mt6895, arm64-v8a

| ID | Camera | Level | Focal length | Zoom | Flash | RAW | Open to other apps |
|---|---|---|---|---|---|---|---|
| 0 | Main, back | FULL | 5.59 mm | 1x to 10x | Yes | Yes | Yes |
| 1 | Front | FULL | 3.23 mm | 1x to 4x | No | Yes | Yes |
| 2 | Back, probably ultrawide | FULL | 1.64 mm | 1x to 5x | Yes | Yes | No |
| 3 | Back, probably macro | LIMITED | 1.77 mm | 1x to 4x | Yes | Yes | No |
| 4 | Logical, combines 0 and 2 | FULL | 5.59 mm | 1x to 4x | Yes | No | No |

## What this means

- Cameras 2, 3 and 4 declare `SYSTEM_CAMERA`, so Android hides them from ordinary apps. This app should see only the main and front cameras here.
- Lens switching between several rear cameras cannot be tested on this phone.
- Both visible cameras report manual sensor control, RAW and burst capture, which suits the later Pro and merging work.
- No camera lists a 60 frames per second range, so video stops at 4K and 30 frames per second.
- Video checked on 2026-12-30: Full HD and 4K, H.264 and HEVC, pause, sound and stabilisation. A clip interrupted by answering a call is kept.
- Scan mode checked on 2026-12-30 with a QR link, QR text and an EAN-13 barcode.
- Lock screen camera checked on 2026-12-30: only the session's photo is shown, and Settings and opening a photo need an unlock.
- Checked on 2026-12-30: flash on, automatic, off and always lit; focus near and far; a photo taken just before locking the phone or switching cameras is kept; photos are upright in every rotation.
- Checked on 2026-12-31: the controls stay at the same end of the phone in reverse landscape, TalkBack announces and works every control, and the device report holds nothing personal.
- Gaps between long exposures measured on 2026-12-31 with the back camera, 6 exposures of 10 s each: at most 0.07 s, with and without RAW. That is short enough for unbroken star trails.
- Pro checked on 2026-12-31 with the back camera: ISO 400 at 1/64 s and ISO 100 at 32 s match the saved details; near and far focus; white balance both ways; RAW and photo pairs with the histogram on; Standard and Private DNGs open in LibRaw, and the Private one names no maker, model or time.
- Exposure and focus bracketing, and auto-level on the back camera, checked on 2026-12-31.
- Star trails on 2026-12-31: 15 shots of 4 s, photo saved 0.4 s after Stop, camera ready after 5.7 s, about 160 to 180 MB of memory. Leaving the app keeps the picture so far.
- After half an hour of camera use while charging, Android reported "severe" heat (45 C at the back).
- Night shots recorded on 2026-12-31 in a very dark room: 15 of 1/15 s at ISO 6400 in the hand, 10 of 1 s at ISO 640 lying still. Merged, both are clearly better than one shot, and an arm moving through the picture leaves no trace.
- Colour noise in the dark is far stronger than brightness noise, up to 50 times what brightness lets expect. The merging allows for it.
- A custom tone curve is applied wrongly: pictures are nearly black, and the result reports a curve of zeros. Night photos therefore keep the camera's own curve.
- Merging 12 shots of 12.6 megapixels took 5.5 s the first time and about 4 s after that, in a debug build.
- An app is frozen soon after the screen turns off, so the screen must stay on while a device test runs.
- Not checked on this phone: a wired headset, TalkBack in Pro, live peaking while focusing, exposures at night.
