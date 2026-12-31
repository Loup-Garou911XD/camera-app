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

`-camera-back` and `-camera-front` also take `imagefile:<file>`, `videofile:<file>` and `image360:<file>` instead of `emulated`. These cameras have no manual control and no RAW, so Pro does not appear with them.

With a panorama, the picture and the gravity sensor both follow the phone when it is turned. `scripts/emulator-scene.py` draws one with a level horizon, turns the phone, and measures photos:

```sh
scripts/emulator-scene.py panorama /tmp/scene.png
# Start the emulator with the usual options, but with -camera-back and -camera-front image360:/tmp/scene.png
scripts/emulator-scene.py turn 0 0 8        # tilts the phone by 8 degrees; 98 is landscape with the same tilt
scripts/emulator-scene.py angle photo.jpg   # +7.9 degrees without auto-level, 0 with it
```

The emulated front camera shows exactly what the back camera shows, while a real one looks the other way and sees the opposite tilt. To act like a real one, turn the scene against the sensor, and wait until Android's gravity sensor has settled:

```sh
scripts/emulator-scene.py turn 0 0 -8; scripts/emulator-scene.py gravity 8; sleep 17
```

For Pro features, give pictures to the code directly. `StarTrailsPictureTest` stacks shots of a drawn, turning sky this way.

## Faking the state of the phone

| State | Command | Back to normal |
|---|---|---|
| Hot (3 is severe, 4 is critical) | `adb shell cmd thermalservice override-status 3` | `adb shell cmd thermalservice reset` |
| Battery almost empty | `adb emu power ac off`, `adb emu power status discharging`, `adb emu power capacity 4` | `capacity 100`, `ac on`, `status charging` |
| Headset button | `adb shell input keyevent 79` | |
| App killed in the middle of something | `adb shell "run-as io.github.loupgarou911xd.camera.debug kill -9 <pid>"` | |

`dumpsys battery set level` does not work for this app, which reads the battery's own value. After a kill during a long exposure, Android keeps the camera busy for up to 15 seconds.
