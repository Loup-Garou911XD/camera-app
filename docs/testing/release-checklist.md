# Release checklist

Run this by hand on a real phone after the automated tests pass. Write device limits in `docs/devices`.
Delete the photos and videos you took when you are done.

## Photos

- [ ] JPEG, HEIC, WebP and PNG each save and open in the gallery.
- [ ] Every lens button and the front camera show a preview and take a photo.
- [ ] Flash off, automatic, on and always lit each do what they say in a dark room.
- [ ] Tapping something near, then something far, brings each into focus.
- [ ] Photos taken in all four rotations are upright in the gallery.
- [ ] Private photos show no camera, time or location details. Standard photos show camera and time.

## Pro

- [ ] ISO, shutter and focus set by hand match the details of a Standard photo.
- [ ] White balance presets and temperatures change the picture as their names say.
- [ ] A photo at the longest shutter time the lens allows is saved, and the countdown fits.
- [ ] A Private and a Standard DNG open in a RAW editor. The Private one shows no time, place, maker or model.
- [ ] RAW and photo with an aid on: the preview runs, and both files are saved under one name.
- [ ] The preview stays smooth with every aid on. Peaking follows the focus, also when zoomed in.
- [ ] Auto-level straightens photos from both cameras, in all four positions, and the right way round.
- [ ] Exposure bracketing gives evenly darker and brighter photos. Focus bracketing moves from near to far.
- [ ] 15 minutes of star trails give unbroken lines. Leaving the app halfway keeps the picture so far.
- [ ] On the emulator: star trails warn about a hot phone and a low battery, end at critical heat (`cmd thermalservice override-status 4`) and at 4 percent (`adb emu power capacity 4`), and are offered again after a crash.
- [ ] After Stop, star trails are saved at once, and the camera is ready again within a minute.
- [ ] The button on a wired headset takes one photo. A double press takes none.

## Night photos

`MergedPhotoTest` checks the moon, two photos in a row and the self-timer with made-up darkness on the emulator. The points below are for a real dark room.

- [ ] With Auto, the moon lights up about a second after it gets dark, once, and goes out in light.
- [ ] A night photo from the hand and one lying still are clearly better than ordinary photos of the same dark scene.
- [ ] In the hand, somebody walking through leaves one outline or none.
- [ ] On a table or tripod, somebody who walks through vanishes without a trace, also near the edge of the picture. Somebody who stays for most of the shots looks solid.
- [ ] On a table, somebody close to the phone who stays or moves a little looks no worse than in an ordinary photo, without patches. Write down how much of the picture they fill: above about a sixth, a ghost can stay.
- [ ] In the hand, a night photo is at least as bright as an ordinary one of the same scene. Try it ever darker, and write down from where on it is brighter and whether its noise is acceptable.
- [ ] The button shows about the time that the shots take, in the hand and on a table. The second photo shows it better than the first.
- [ ] On a table, press the shutter with a finger, then with the self-timer. If the button showed the longer time but the photo took the shorter one, the press shook the phone: write it down.
- [ ] Write down how many shots the phone merges in 6 seconds in the hand, in a very dark room. A Standard photo's exposure time is the sum of its shots, and 15 shots of 1/15 s make one second.
- [ ] The photo is saved within 4 seconds after the last shot, and the next one can be taken meanwhile.
- [ ] With the self-timer, switching the light off during the countdown still gives a photo.
- [ ] A lamp in a dark room keeps its shape and colour.
- [ ] Stopping early, leaving the app and turning the phone away each still save one photo.
- [ ] TalkBack reads the button with its state, and "Hold still".

## HDR photos

`MergedPhotoTest` checks Auto, HDR and night in turn, and the self-timer with made-up contrast on the emulator. The points below need a real room with a sunny window.

- [ ] With Auto, the letters HDR light up about a second after the window comes into view, and go out in even light.
- [ ] Moving the phone around for a minute in daily scenes does not switch it back and forth, and the camera's restart hardly shows.
- [ ] Auto also lights up HDR for a bright sky or a sunlit wall without dark parts, and not for an ordinary street. Write down places where it is wrong, since the preview of each phone shows contrast differently. Under a dull white sky it may light up and gain little.
- [ ] The photo shows the room nearly as bright as an ordinary photo and what is outside the window. It looks natural, neither flat nor grey.
- [ ] There are no light or dark rims along the window frame, and no steps on smooth dark walls.
- [ ] Someone walking past the window leaves one outline.
- [ ] A scene with little contrast and HDR chosen by hand looks like an ordinary photo.
- [ ] The next photo can be taken at once, and the last one is saved within 4 seconds.
- [ ] TalkBack says whether the next photo will be a night or an HDR photo.

## Panoramas

`PanoramaOnCameraTest` checks every format and privacy level on the emulator, and the other modes afterwards. The emulator has a perfect lens, no blur and an even turn, so the points below need a real phone.

- [ ] A turn of 180 degrees by hand, upright and sideways, to either side, gives one photo without visible joins, with a straight horizon and nothing missing or twice.
- [ ] Each rear lens that offers panoramas can be joined. A lens that bends straight lines by a few percent can make the second photo not fit.
- [ ] The first turn after an installation, in about 20 seconds, is complete. Joining is slowest then. If the phone falls behind, "Slower" appears well before the turn could end as too fast, and slowing down saves it.
- [ ] Write down how long joining one photo takes in real places, for example a street with trees and a room: the second photo of the first turn, and the later ones. It is the time from the light vibration until the strip grows. On the emulator, with nothing else running on the computer, it is 1.4 to 2.9 seconds for the second, of which the first turn after an installation takes 2.4 to 2.9, and 0.8 to 3.4 for the later ones. A busy computer makes it longer. If "Slower" shows with nearly every photo at an ordinary speed, joining is too slow for that phone.
- [ ] Indoors, with furniture one metre away, the joins are acceptable.
- [ ] In dim light "Slower" appears before the photos blur.
- [ ] Under lamps on mains power, also cheap LED ones, no dark bands differ from one part of the panorama to the next. Where the camera reports such lamps, which pulse 100 or 120 times a second, and the ISO can make up for it, the photos are taken at 1/100 or 1/120 s instead of 1/200 s, and "Slower" appears at about half the speed. The same goes for night and HDR photos, whose shots are open for whole pulses where that is possible. If there are bands, write down the lamp, the phone, the country and whether the ordinary photo has them too. Not every phone reports lamps, and without a report nothing changes.
- [ ] Standing still with the phone in the hand ends the turn after about 10 seconds, although the hand sways.
- [ ] The photo is saved within 5 seconds after the last shot, also after ten panoramas in a row, and the app is not closed for lack of memory.
- [ ] Photo, Pro and Video expose and focus by themselves afterwards, and zoom and flash are as before.
- [ ] One light vibration for each photo and two strong ones at the end can be told apart.
- [ ] TalkBack reads the corrections before the progress, and does not talk without a pause.

## Video

- [ ] Every quality and format offered in settings records and plays with sound.
- [ ] Pause and resume give one continuous clip.
- [ ] A call answered while recording leaves a playable clip.

## Screen

- [ ] With auto-rotate on, all controls stay reachable in every rotation, also while recording.
- [ ] With the largest text size, no control is cut off or covered.
- [ ] With TalkBack, every control is announced and works without gestures.

## Lock screen

- [ ] Only shots from this session are visible.
- [ ] Settings, privacy level, opening a shot and opening or sharing a code need an unlock.

## When things go wrong

- [ ] Camera denied: the app explains why it needs it, and leads to system settings once Android stops asking.
- [ ] Microphone denied: video records without sound and says so.
- [ ] Location denied: photos save without a place.
- [ ] Camera switched off in quick settings: Android 12 and later offer to turn it on when the app opens. After "Cancel" the preview stays black, because Android sends black pictures and does not tell the app. Once it is on again, the preview comes back.
- [ ] Another app takes the camera: the message says so, and the preview returns afterwards.
- [ ] Storage full: photos say they were not saved, and a clip is kept up to that point.
- [ ] Chosen folder deleted: the photo goes to DCIM/Camera, and the app says so.

## Device report

- [ ] Sharing the report from settings lists lenses and failures, and nothing personal.
