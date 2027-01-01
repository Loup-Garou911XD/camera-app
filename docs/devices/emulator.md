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
- Colour and noise details in DNG files from a real sensor, and how much noise night photos really have. The emulated
  pictures have none, and the noise of [the real places](#real-places-with-noise) is a model.
- Custom brightness curves. The emulator ignores them but reports that it used them.
- Peaking on real scenes, battery use and heat during star trails, and the headset button.

## Which camera for what

| Start with | Shows | Has | Lacks |
|---|---|---|---|
| `-camera-back emulated` | A house of 20x20 tiles, with a shaking hand | ISO, shutter, RAW, Pro, night and HDR photos | Noise, focus, white balance, flash light, exposure that follows the scene |
| `-camera-back environment` | Our own film, picture, panorama or colour, changed while it runs | Preview, photo, video, scan, histogram | ISO, shutter, RAW, Pro, night and HDR photos |

## Our own films and pictures

The emulator can change what the `environment` camera shows at any time, also without a window. It needs a file
`environment.ini` in the AVD when it starts, or it refuses later changes. Delete the file afterwards.

```sh
scripts/emulator-feed.py draw count /tmp/count.mp4
printf 'version=1\nscene.mode=color:#808080\nbackground.enabled=false\n' > ~/.android/avd/camera-test.avd/environment.ini
# Start the emulator with the usual options, but with -camera-back environment -camera-front environment
scripts/emulator-feed.py show videofile:/tmp/count.mp4     # also imagefile:, image360: and color:#000000
scripts/emulator-feed.py pause                             # and play
scripts/emulator-feed.py frames recording.mp4              # reads the number in every recorded frame
```

- Films play at 30 pictures a second and start again at the end. They have no sound for the microphone.
- An upright phone shows only the left 900 of 1600 columns of a 1600x1200 picture, and 675 in video. The script draws
  for that. In landscape the whole picture is seen.
- White arrives as 235 and black as 16, so the zebra never shows. Test it on the sky of the house instead.
- `draw code /tmp/code.png TEXT` makes a QR code, or a barcode from 13 digits.
- `image360:` with `scripts/emulator-scene.py turn 0 Y 0` turns the phone to the side, for panoramas.
- `emulator-feed.py` needs numpy, OpenCV, ffmpeg, curl, qrencode and zbarimg.
- Never use `webcam` as a source: it shows the real room.

Measured on 2026-12-31 with emulator 37.3.10: a recording of 9.8 s had 296 frames at 30.0 per second, of which 294 were
new, one repeated and one skipped.

## Night photos with noise, shake and somebody walking

The `environment` camera cannot take night photos, so noisy shots are drawn and merged on the computer:

```sh
scripts/emulator-feed.py shots /tmp/clean clean; scripts/emulator-feed.py shots /tmp/noisy
for s in clean noisy; do NIGHT_SHOTS=/tmp/$s ./gradlew :core:imaging:testDebugUnitTest --rerun --tests '*RealShotsTest'; done
scripts/emulator-feed.py rest /tmp/clean/single.png /tmp/noisy/single.png /tmp/noisy/merged.png
```

Noise fell from 5.8 to 1.7, and the walker had one outline. `lamp` instead of `clean` turns up the light halfway. The
noise is a model, not a recording of a sensor.

## Light and movement in front of the camera with manual exposure

`scripts/emulator-light.py` writes into the memory of the camera process of the `emulated` camera. It needs `adb root`,
which this image allows. Everything is gone after a restart.

```sh
scripts/emulator-light.py sun 5000       # dusk at once; 100000 is the usual day
scripts/emulator-light.py walk 12        # a pillar crosses the picture in 12 s, also during a night photo
scripts/emulator-light.py tiles FILE     # our own picture of 20x20 tiles, from the next opening of a camera on
scripts/emulator-light.py lenses two     # a second back lens instead of the front camera: a 0.5x button appears
scripts/emulator-light.py restore        # also shows what the app does when the camera process dies
```

The automatic exposure of this camera ignores the picture and stays at ISO 100, so the moon never lights up by itself.
Choose Night by hand. Colours of `tiles` are only roughly right.

## Real places with noise

`scripts/scenes/` puts a real place, from an all-round picture with real light, in front of the `emulated` camera. The
debug app then takes ordinary, HDR and night photos, videos and series for a panorama of it, with manual exposure and
noise that follows light and ISO, and the results can be measured against what the camera should have seen.

### What they need

- The emulator started with `-camera-back emulated -camera-front emulated`, and the debug app installed on it.
- One system image: Android 14, x86_64, without the Play Store (`adb root`). `scene.py` replaces code in one camera
  library and refuses any other by its checksum.
- gcc, Python 3.11 or newer with numpy and OpenCV, curl and adb. `ANDROID_HOME` is used to find adb.
- The pictures: CC0, from Poly Haven, about 250 MB, kept outside the repository. `python3 -I scripts/scenes/fetch.py`
  downloads them into `$SCENES/downloads` and checks each. `SCENES` is `~/android-build/real-scenes` if it is not set.

### What they change

`show` writes into the memory of the camera process of the running emulator. While a scene is shown, adb runs as root,
SELinux is Permissive, the camera's largest JPEG is raised, and the phone's turning sensor reports a shake. So do not
run device tests then. `off` puts all of it back, and a restart of the emulator does too, since nothing is written to
its disk. `off` also looks whether the turning sensor is at rest again, and resets it if not. Close the app before the
first `show`, which restarts the camera process. Do not use `emulator-light.py` at the same time.

The shell scripts use `emulator-5554` only and take `emulator.lock` in the folder above `$SCENES`, unless the caller
holds it and sets `EMULATOR_LOCKED`. `scene.py` takes `ANDROID_SERIAL` and no lock. The shell scripts find buttons by
their English labels, and `walk.sh` and `pano.sh` press the shutter where it is on a 1080x2400 screen. Their photos stay
in the emulator's `DCIM/Camera`, and the app keeps the last choice of Night and HDR.

### Show, turn, judge, walk

```sh
cd scripts/scenes
python3 -I scene.py scenes                  # the places
python3 -I scene.py show alley 0            # place and direction; options in `python3 -I scene.py`
python3 -I scene.py turn 30 2 1             # yaw, pitch, roll, while the camera runs
python3 -I scene.py sweep 0 90 6            # turns evenly in 6 seconds
python3 -I scene.py truth /tmp/truth.png    # what the camera should see, without noise
python3 -I scene.py off                     # the usual camera again
./judge.sh alley alley 0 HDR                # ordinary, merged and Auto, in the hand and still, measured
./walk.sh night night -135 Night 3 3.5 4 4.5    # somebody walks through while the photo is taken
./pano.sh alley alley -180 160 20 ae=1.2    # a series while turning, with the true angles
```

- `judge.sh` and `walk.sh` put photos into `$OUT/hdr`, `$OUT/night` or the named folder. `OUT` is `$SCENES/photos` if
  it is not set. `python3 -I angles.py $SCENES/photos/pano/alley alley` checks the angles of a series.
- What `judge.sh` prints for Auto is the button's label: "Auto" alone means an ordinary photo.
- The numbers of `walk.sh` are when it presses, in seconds after the walker has started again, every 5 seconds. The
  emulated camera begins to expose about 2 seconds later, which depends on the computer. Take ordinary photos (`Off`)
  at the same times to see where the walker then is. On 2027-01-01 an ordinary photo had him in the
  middle at 0 and gone at 1.4, and a night photo lying still showed him as a ghost at 3, 3.5 and 4.
  Since most shots decide there, he has vanished without a trace in 24 photos at 3 to 4.5. Look at bright things he
  passes, such as the white car: rounding once left dark squares there.

### What is real, a model or a guess

- Real: the places and how bright their parts are against each other.
- Models: noise from light and ISO, vignetting, distortion, stray light, rolling shutter, motion blur, hand shake,
  automatic exposure, and the drawn person.
- Guesses: how bright each place is in absolute terms, the strength of the noise (full at 2000 electrons at ISO 100),
  vignetting, distortion, stray light, rolling shutter and shake. None was measured on a phone.

So compare two photos of one scene, and do not read noise or colour as what a phone would give. Also: photos have 2.6
megapixels, white is slightly pink, ordinary photos are about 0.15 stops too dark, the JPEGs are compressed strongly,
there is no parallax and no faces or focus, and RAW has only rough colours.

## Panoramas and tilting the phone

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

### Turning smoothly

The game rotation vector and the gyroscope follow every turn, with both kinds of camera. `room` draws posts numbered
every 10 degrees and needs OpenCV and numpy, and `sweep` turns the running emulator at an even speed.

```sh
scripts/emulator-scene.py room /tmp/room.png
# Start the emulator with the usual options, but with -camera-back and -camera-front image360:/tmp/room.png
scripts/emulator-scene.py sweep 0 -90 6      # turns 90 degrees to the right in 6 s; a fourth number holds a tilt Z
```

`TurnSensorTest` checks what the app reads. Run the sweep a second or two after the test has started, with the angle
to the right as its argument:

```sh
./gradlew :feature:capture:assembleDebugAndroidTest
adb install -r -t feature/capture/build/outputs/apk/androidTest/debug/capture-debug-androidTest.apk
T=io.github.loupgarou911xd.camera.feature.capture
adb shell am instrument -w -e class $T.TurnSensorTest -e turn 90 $T.test/androidx.test.runner.AndroidJUnitRunner
```

Measured on 2027-01-01: 89.6 to 90.3 degrees for a sweep of 90, a value every 20 ms.

- A growing Y in `turn` and `sweep` turns the phone to the left, so the scene moves right. Growing X looks up.
  Growing Z leans the phone to the left.
- The numbers on the posts grow to the right. At `turn 0 0 0` post 18 is just right of the middle.
- With an `image360` camera an upright phone sees about 53 degrees from side to side and 67 from bottom to top, in a
  960x1280 photo. Its focal length and sensor size claim about 88 and 104, so do not work out angles from those.
- The `image360` cameras report the timestamp source `UNKNOWN`, the `emulated` ones `REALTIME`.
- The `image360` camera does not sit in the middle of the picture around it, but off it by 6 percent of the distance.
  Overlapping photos therefore differ by 2.3 percent in size, and the app rightly refuses to join them.

### Panoramas from the button to the file

`PanoramaOnCameraTest` needs only the usual emulated camera: it makes up the motion and draws the photos that fit it. It
saves panoramas in every format and privacy level, and checks the files and the other modes afterwards.

With the argument `turns` the same class uses the emulator's own sensors and the `room` in an `image360` camera. It corrects
the camera's place, and the app is told that the camera can hold its exposure, which the real app does not believe.
It presses when the phone has come to rest after a movement, so it needs one sweep more than `turns`: the first only
brings the phone to the start. Sweep over 140 degrees in 20 seconds, rest for 7 seconds, and go back the same way:

```sh
./gradlew :feature:capture:assembleDebugAndroidTest
adb install -r -t feature/capture/build/outputs/apk/androidTest/debug/capture-debug-androidTest.apk
T=io.github.loupgarou911xd.camera.feature.capture
adb shell am instrument -w -e class $T.PanoramaOnCameraTest#theRoomIsSeenWholeAndInOrder -e turns 2 \
  $T.test/androidx.test.runner.AndroidJUnitRunner &
sleep 4
scripts/emulator-scene.py sweep 70 -70 20; sleep 7
scripts/emulator-scene.py sweep -70 70 20; sleep 7
scripts/emulator-scene.py sweep 70 -70 20; wait
```

`SoakTest#tenPanoramasInARowAreAllReadable` in `:app`, also with `turns`, needs a camera with manual exposure whose
pictures follow the turn. Neither kind of camera has both by itself: with `image360` the app does not offer panoramas,
because that camera cannot hold its exposure, and the pictures of `emulated` do not follow the turn, so they cannot be
joined. The test has passed on the emulator with the `emulated` camera changed for the time of the test, so that it showed
a drawn room from where the phone pointed. That change is not in this repository. It needs about 13 minutes, with sweeps
between -72 and 72 degrees in 30 seconds each and 7 seconds of rest.

## Darkness

The emulated scene is always bright, but short exposures make it dark. `RecordShotsTest` takes the shots of a night photo that way, and `RealShotsTest` merges them on the computer:

```sh
T=io.github.loupgarou911xd.camera.feature.capture
./gradlew :feature:capture:assembleDebugAndroidTest
adb install -r -t feature/capture/build/outputs/apk/androidTest/debug/capture-debug-androidTest.apk
adb shell pm grant $T.test android.permission.CAMERA
adb shell am instrument -w -e class $T.RecordShotsTest -e nightShots dark -e iso 100 -e shutterUs 60 $T.test/androidx.test.runner.AndroidJUnitRunner
adb pull /sdcard/Android/data/$T.test/files/night/dark /tmp/
NIGHT_SHOTS=/tmp/dark ./gradlew :core:imaging:testDebugUnitTest --rerun --tests '*RealShotsTest'
```

`about.txt` holds the brightening, which can be changed before merging. The scene shakes a little between shots, which shows whether merging leaves traces. `CompareSettingsTest` with `-e compareSettings true` logs how bright pictures get with each way of asking for plain shots.

## Faking the state of the phone

| State | Command | Back to normal |
|---|---|---|
| Hot (3 is severe, 4 is critical) | `adb shell cmd thermalservice override-status 3` | `adb shell cmd thermalservice reset` |
| Battery almost empty | `adb emu power ac off`, `adb emu power status discharging`, `adb emu power capacity 4` | `capacity 100`, `ac on`, `status charging` |
| Headset button | `adb shell input keyevent 79` | |
| App killed in the middle of something | `adb shell "run-as io.github.loupgarou911xd.camera.debug kill -9 <pid>"` | |

`dumpsys battery set level` does not work for this app, which reads the battery's own value. After a kill during a long exposure, Android keeps the camera busy for up to 15 seconds.
