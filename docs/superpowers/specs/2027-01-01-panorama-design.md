# Panorama: design

Covers part 6c of the overall plan. It builds on the designs of night mode and HDR in this folder, whose rules still apply unless this file changes them. Status: approved 2027-01-01.

## Outcome

One press and one slow turn give a wide photo of up to 180 degrees. It is as sharp as a photo that was reduced a little, has no visible seams or bands in the sky, and its horizon is straight.

**Decided with the project owner:**
- The app takes real photos by itself while the phone turns, and joins them. Strips from the live picture would be less sharp, and dots to aim at would be slow.
- It is a mode of its own.
- It works to the left and to the right, with the phone upright or sideways.
- Stopping keeps what there is so far.
- Brightness, focus and colour stay fixed during the turn.

### Not in this spec

A full circle, several rows above each other, turning up or down, night and HDR panoramas, RAW, zoom, the front camera, video of the turn, and the marks that make viewers show a photo as a sphere.

## Using it

1. Choose **Panorama** in the mode row. The text says "Press the shutter, then turn slowly".
2. Press the shutter. The first photo is taken at once. An arrow points both ways until the phone has turned a few degrees, which decides the direction.
3. A strip shows the panorama growing, and a line shows how level the phone is held. The app says "Slower" if the picture would blur, and "Higher" or "Lower" if the phone leaves the line.
4. It ends at 180 degrees, on a second press, or after 10 seconds without turning. Turning back by more than a third of a picture ends it too.
5. The camera is ready again, and the photo appears when it is joined and saved.

- Each photo gives a short vibration, the end a longer one. TalkBack speaks the same hints and how far the turn has come, so that it can be used without seeing the screen.
- Every hint has words, not only a colour or an arrow.
- Before the press, tap to focus, brightness, self-timer, volume keys and headset button work as for any photo. Formats, privacy levels, location and the lock screen do too. Flash stays off.
- If the turn ends before a second photo was taken, the first is saved as an ordinary photo.

### When it is offered

- With a gyroscope and a back lens whose exposure can be fixed, by hand or with the camera's own lock. Otherwise the mode is missing.
- Not when another app asks for a photo.

## Taking the photos

- Focus and exposure come to rest first, as for HDR. Then exposure, focus and white balance are fixed for the whole turn. It is best to start where the light is average, and the first hint says so.
- A photo is taken every third of a picture's width. With a usual main lens that is about 15 degrees upright, so 180 degrees take about 12 photos and at least 12 seconds.
- Where the light allows, the shutter is shortened to 1/200 s and the ISO raised by at most 4 times for it.
- "Slower" appears when the turn would blur by more than 3 pixels of the finished photo, or when the camera cannot keep up. In dim light, the turn has to be slower.
- If the turn was so fast that two photos share less than a quarter of their width, the panorama ends with the last one that fits, and the app says so.
- Leaving the app, losing the camera and critical heat end the turn. What was taken is saved.

## Joining

Photos are joined while the turn goes on, so that only the panorama and the newest two photos are in memory.

1. **Place:** the motion sensors tell roughly where each photo belongs. It is projected onto the inside of a cylinder around the camera, whose size follows from the lens's angle of view. Gravity gives the level.
2. **Alignment:** the `Aligner` of night mode compares the overlap and corrects the rest. It also corrects the lens's angle of view after the first pairs. Where nothing can be recognised, as in plain sky, the motion sensors decide. They also decide where little but one narrow thing can be recognised and it is 2 degrees or more from where they expect it, because it may be somebody walking.
3. **Seam:** inside the overlap, a line from top to bottom is searched along which both photos differ least. It goes around people and close objects instead of through them.
4. **Crossing over:** near the seam, small remaining shifts are spread out so that lines meet. Differences in brightness, such as darker corners, are evened out over a wide area, while details change over within a few pixels.
5. **Trimming:** the largest upright rectangle without empty borders is kept.

- The finished photo has at most 24 megapixels, about 7,700 by 3,100 for 180 degrees upright. More does not fit into the memory of many phones.
- If memory runs out, the panorama is made at half the size. If that fails too, the first photo is saved, and the app says so.
- A photo that does not fit ends the panorama before it.

**Known limits:** things very close to the camera can break slightly at a seam, because the camera moves as well as turns. Somebody who walks along with the turn can appear more than once.

## Details in the file

Standard photos carry the ISO, the time of a single exposure and the time of the press. Private photos carry nothing, as always. Positions and motion data are never saved or logged.

## Measured first

Before the mode is built, these are measured. If one fails, the owner decides how to go on.
- Drawn turns, with a wrong angle of view, wrong motion data, dark corners and noise, show whether the joining works.
- Memory and time for 12 photos of 12 megapixels on the emulator. The target is that joining keeps up with one photo a second.
- Whether the emulator's motion sensors follow when the phone is turned smoothly.

## Structure

- `core:imaging`: `Cylinder` for the projection, `SeamFinder`, and `Panorama`, which takes photos one by one and gives the finished picture. Plain Kotlin without Android, next to `Aligner`, which stays as it is.
- `core:camera`: a mode `PANORAMA`, the angle of view of a lens, and fixing exposure with the camera's own lock where there is no manual exposure. The preview keeps running between photos.
- `core:media`: `PhotoSource.Made` is used as it is.
- `feature:capture`: `TurnGuide` in plain Kotlin decides from the motion data when to take a photo and which hint to show. `PanoramaController` with its own actions, composables and strings file stands behind `ShotContext`, like the other parts.

## Testing

- **Drawn turns** on the JVM: a room with straight lines, a plain sky, a person walking with and against the turn, a close object, both directions, upright and sideways.
- **Fake camera:** hints, both directions, stopping early, turning back, turning too fast, leaving, a lost camera, too little memory.
- **Emulator:** its camera shows a drawn all-round scene while a script turns the phone, from the button to the file. That camera gives only small photos and has no exposure lock, so the test tells the app that it has one. Full size and fixed exposure are tested with the usual emulated camera and made-up motion data.
- Both screen sizes, both landscapes, the largest text and TalkBack labels are checked as before. The mode row gets a fifth entry and must still work on the small screen.

## Done when

- In drawn turns, lines meet at the seams within 1 pixel, and within 2 if the angle of view is wrong by 3 percent and the motion data by 2 degrees.
- A level horizon stays straight within 0.5 degrees and upright lines stay upright.
- An even sky shows no step of more than 2 of 255 levels.
- A person crossing against the turn appears once or not at all, and never cut in half.
- On the emulator, a turn of 180 degrees gives a photo that covers at least 170 degrees with everything in its right order.
- 10 panoramas in a row lose none, the photo is saved within 5 seconds after the last shot, and everything that worked before still does.

## What stays unknown without a phone

How steadily people turn, blur in real light, real lenses and their distortion, close objects, how fast a phone takes full-size photos while the preview runs, and its speed and memory. The release checklist will list these.

## To look at before a public release

Guiding the user through a panorama and hiding seams are well-known methods, but patents exist in this area too. This belongs to the same check as night mode and HDR.
