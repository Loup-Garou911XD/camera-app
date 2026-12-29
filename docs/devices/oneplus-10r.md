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
