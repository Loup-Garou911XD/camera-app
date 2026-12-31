# Android emulator

Android 14 image, started with `-camera-back emulated -camera-front emulated`. Read with `dumpsys media.camera` on 2026-12-31.

| | Back | Front |
|---|---|---|
| Level | LEVEL_3 | FULL, logical |
| ISO | 100 to 1600 | 100 to 1000 |
| Shutter | 1/1,000,000 s to 0.3 s | 1/73,000 s to 10.3 s |
| Closest focus | 5 cm | about 10 cm |
| White balance | Automatic, four presets, manual gains | Automatic, all presets, manual gains |
| RAW | 1856x1392 | 1920x1440 |
| Outputs at once | 1 RAW, 3 processed, 1 JPEG | 1 RAW, 3 processed, 2 JPEG |

So manual exposure, long exposures, RAW and all outputs together can be tested here.

## Only a real phone can prove

- That focus distance, white balance and exposure change the picture as expected.
- Exposures longer than 10 s, and the gaps between them.
- That a phone maker's camera accepts all outputs together, and how it refuses them.
- Colour and noise details in DNG files from a real sensor.
- Peaking on real scenes, battery use and heat during star trails, and the headset button.

## Feeding the cameras other pictures

`-camera-back` and `-camera-front` also take `imagefile:<file>`, `videofile:<file>` and `image360:<file>`. These cameras have no manual control and no RAW, so Pro does not appear.

- With a panorama (`image360`), the picture and the gravity sensor both follow the phone when its rotation is set through the emulator's control port (`setPhysicalModel`, `ROTATION`). Checked on 2026-12-31: auto-level turns 8 degrees of tilt into at most 0.4.
- The front camera then shows exactly what the back camera shows. To act like a real one, turn the scene one way and set the acceleration sensor to the opposite tilt, and wait until the gravity sensor has settled.
