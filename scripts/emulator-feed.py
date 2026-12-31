#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Sends our own pictures and films through the emulated camera while the emulator runs.

Start the emulator with -camera-back environment -camera-front environment, then:

emulator-feed.py show videofile:/full/path.mp4    also imagefile:, image360: and color:#rrggbb
emulator-feed.py pause | play                     stops or continues the film
emulator-feed.py which                            prints what the camera shows now
emulator-feed.py draw KIND FILE                   count | light | night | still-night | chart | code TEXT
                                                  (13 digits make a barcode)
emulator-feed.py shots FOLDER [clean | lamp]       "night" as shots for RealShotsTest. clean leaves noise and walker out,
                                                  lamp doubles the values of the last six shots
emulator-feed.py rest TRUTH.png PHOTO.png...      how far merged pictures are from the clean one
emulator-feed.py frames VIDEO...                  reads the numbers in a recording of "count"

Needs numpy and OpenCV for Python, ffmpeg, curl, qrencode and zbarimg.
"""
import glob
import json
import os
import pathlib
import re
import struct
import subprocess
import sys
import tempfile

RATE = 30
WIDTH, HEIGHT = 1600, 1200
# An upright phone sees only this left part of a picture, and in video only the first 675 columns of it.
TALL = (900, 1200)
SCENE = "android.emulation.control.incubating.VirtualSceneService"
CONTROL = "android.emulation.control.EmulatorController"


def call(method, message=b""):
    """One call to the emulator's control port, which listens only on this computer. Returns the answer's bytes."""
    running = glob.glob(f"/run/user/{os.getuid()}/avd/running/pid_*.ini")
    if not running:
        sys.exit("No emulator is running")
    with open(max(running, key=os.path.getmtime)) as file:
        details = dict(line.strip().split("=", 1) for line in file if "=" in line)
    with tempfile.NamedTemporaryFile() as headers:
        answer = subprocess.run(
            ["curl", "-s", "-m", "20", "--http2-prior-knowledge", "-D", headers.name, "--data-binary", "@-",
             "-H", "content-type: application/grpc", "-H", "te: trailers",
             "-H", f"authorization: Bearer {details.get('grpc.token', '')}",
             f"http://127.0.0.1:{details['grpc.port']}/{method}"],
            input=b"\0" + struct.pack(">I", len(message)) + message, capture_output=True)
        said = pathlib.Path(headers.name).read_text(errors="replace")
    if "grpc-status: 0" not in said:
        sys.exit("The emulator refused:\n" + said)
    return answer.stdout[5:]


def show(mode):
    kind, _, argument = mode.partition(":")
    if kind not in ("videofile", "imagefile", "image360", "color", "virtualscene"):
        sys.exit("Unknown kind of picture: " + kind)
    if kind.endswith(("file", "360")):
        mode = f"{kind}:{os.path.abspath(argument)}"
    text = f"version=1\nscene.mode={mode}\nbackground.enabled=false\n".encode()
    size = bytes([len(text)]) if len(text) < 128 else bytes([len(text) & 127 | 128, len(text) >> 7])
    if call(f"{SCENE}/reloadEnvironment", b"\x0a" + size + text) != b"\x08\x01":
        sys.exit("The emulator could not show " + mode)


def film(path, count, picture):
    """Writes [count] pictures, each made by picture(number), as a film that keeps fine noise."""
    height, width = picture(0).shape[:2]
    coder = subprocess.Popen(
        ["ffmpeg", "-v", "error", "-y", "-f", "rawvideo", "-pix_fmt", "bgr24", "-s", f"{width}x{height}",
         "-r", str(RATE), "-i", "-", "-c:v", "libx264", "-preset", "ultrafast", "-crf", "6", "-g", "15",
         "-pix_fmt", "yuv420p", "-color_range", "tv", "-colorspace", "smpte170m", path], stdin=subprocess.PIPE)
    for number in range(count):
        coder.stdin.write(picture(number).tobytes())
    coder.stdin.close()
    if coder.wait():
        sys.exit("ffmpeg failed")


def code(text, size):
    import cv2
    import numpy as np
    rows = subprocess.run(["qrencode", "-t", "ASCII", "-m", "2", "-l", "M", text], capture_output=True, text=True,
                          check=True).stdout.splitlines()
    small = np.array([[0 if row[x] == "#" else 255 for x in range(0, len(row), 2)] for row in rows if row], np.uint8)
    return cv2.cvtColor(cv2.resize(small, (size, size), interpolation=cv2.INTER_NEAREST), cv2.COLOR_GRAY2BGR)


def wide(image):
    """Fills up the part that an upright phone does not see."""
    import cv2
    return cv2.copyMakeBorder(image, 0, 0, 0, WIDTH - image.shape[1], cv2.BORDER_CONSTANT, value=(110, 110, 110))


def corners(image):
    """Red, green, blue and yellow, clockwise from the top left, show turning and mirroring."""
    s = 150
    image[:s, :s] = (0, 0, 230)
    image[:s, -s:] = (0, 200, 0)
    image[-s:, -s:] = (230, 0, 0)
    image[-s:, :s] = (0, 220, 230)
    return image


def count(number):
    """A numbered code, and a bar that crosses the picture once a second."""
    import numpy as np
    width, height = TALL
    image = np.full((height, width, 3), 110, np.uint8)
    corners(image)
    x = int(number % RATE / RATE * width)
    image[200:280, x:x + 30] = 255
    image[370:830, 107:567] = code(f"N{number:05d}", 460)
    return wide(image)


def still_scene():
    """Fine lines, letters, coloured fields and a grey ramp, as light between 0 and 1. Larger than the film."""
    import cv2
    import numpy as np
    h, w = HEIGHT + 200, WIDTH + 200
    image = np.full((h, w, 3), 0.35, np.float32)
    image[:, :, 0] += np.linspace(0, 0.1, w)[None, :]
    for i, colour in enumerate([(0.1, 0.1, 0.7), (0.1, 0.6, 0.1), (0.7, 0.2, 0.1), (0.1, 0.6, 0.7), (0.5, 0.5, 0.5)]):
        image[200:420, 300 + i * 240:500 + i * 240] = colour
    for i in range(10):
        image[480:600, 300 + i * 120:420 + i * 120] = i / 9
    for i, step in enumerate((3, 4, 6, 8, 12)):
        for x in range(300 + i * 240, 500 + i * 240, step * 2):
            image[660:820, x:x + step] = 0.95
    letters = np.zeros((h, w), np.uint8)
    cv2.putText(letters, "NIGHT 0123456789", (300, 960), cv2.FONT_HERSHEY_SIMPLEX, 3.2, 230, 6, cv2.LINE_AA)
    cv2.putText(letters, "small letters to read when noise is gone", (300, 1060), cv2.FONT_HERSHEY_SIMPLEX, 1.2, 205,
                2, cv2.LINE_AA)
    image = np.maximum(image, letters[:, :, None].astype(np.float32) / 255)
    return image


SCENE_LIGHT = 0.10          # how dark the night is
ELECTRONS = 180             # a full pixel of the pretended sensor at this darkness; fewer is noisier


def night(number, noisy=True, shake=True, walker=True, cache={}):
    """A dark scene with photon and colour noise, a shaking hand, and somebody who walks through."""
    import cv2
    import numpy as np
    if not cache:
        cache["scene"], cache["random"] = still_scene(), np.random.default_rng(1)
    t = number / RATE
    dx = 6 * np.sin(2 * np.pi * 0.9 * t) + 2.5 * np.sin(2 * np.pi * 5.3 * t) if shake else 0
    dy = 4 * np.sin(2 * np.pi * 1.3 * t + 1) + 2 * np.sin(2 * np.pi * 6.1 * t) if shake else 0
    light = cv2.warpAffine(cache["scene"], np.float32([[1, 0, dx - 100], [0, 1, dy - 100]]), (WIDTH, HEIGHT))
    if walker:
        x = int((t % 5) / 5 * (WIDTH + 300)) - 150
        cv2.ellipse(light, (x, 760), (70, 260), 0, 0, 360, (0.75, 0.55, 0.3), -1)
        cv2.circle(light, (x, 450), 55, (0.45, 0.6, 0.8), -1)
    if noisy:
        random = cache["random"]
        full = light * ELECTRONS
        full = full + random.standard_normal(light.shape, np.float32) * np.sqrt(full + 9)
        # Colour noise is coarse on real sensors after their own smoothing.
        coarse = random.standard_normal((HEIGHT // 4, WIDTH // 4, 3), np.float32) * 6
        full += cv2.resize(coarse, (WIDTH, HEIGHT))
        light = full / ELECTRONS
    return (np.clip(light * SCENE_LIGHT, 0, 1) ** (1 / 2.2) * 255 + 0.5).astype(np.uint8)


def light(number):
    """Five seconds in the dark, then the lamp goes on for five."""
    image = count(number)
    return image if number % 300 >= 150 else image // 12


def chart():
    """Colour fields, a grey ramp, black and white fields, and marked corners."""
    import cv2
    import numpy as np
    width, height = TALL
    image = np.full((height, width, 3), 128, np.uint8)
    corners(image)
    for i, colour in enumerate([(0, 0, 200), (0, 200, 0), (200, 0, 0), (200, 200, 200), (40, 40, 40)]):
        image[250:400, 100 + i * 140:240 + i * 140] = colour
    for x in range(100, 800):
        image[450:550, x] = (x - 100) * 255 // 699
    image[600:750, 100:450], image[600:750, 450:800] = 0, 255
    cv2.putText(image, "ABC 123", (220, 950), cv2.FONT_HERSHEY_SIMPLEX, 4, (255, 255, 255), 10)
    return wide(image)


def codes(text):
    """Thirteen digits become an EAN-13 barcode, anything else a QR code."""
    import numpy as np
    width, height = TALL
    image = np.full((height, width, 3), 150, np.uint8)
    if not re.fullmatch(r"\d{13}", text):
        image[350:850, 200:700] = code(text, 500)
        return wide(image)
    odd = "0001101 0011001 0010011 0111101 0100011 0110001 0101111 0111011 0110111 0001011".split()
    orders = "LLLLLL LLGLGG LLGGLG LLGGGL LGLLGG LGGLLG LGGGLL LGLGLG LGLGGL LGGLGL".split()
    turned = str.maketrans("01", "10")
    left = "".join(odd[int(d)] if k == "L" else odd[int(d)].translate(turned)[::-1]
                   for d, k in zip(text[1:7], orders[int(text[0])]))
    bars = "101" + left + "01010" + "".join(odd[int(d)].translate(turned) for d in text[7:]) + "101"
    image[400:800, 40:635] = 255
    for i, bar in enumerate(bars):
        if bar == "1":
            image[450:750, 100 + i * 5:105 + i * 5] = 0
    return wide(image)


def draw(kind, path, text=""):
    import cv2
    match kind:
        case "count":
            film(path, 10 * RATE, count)
        case "night":
            film(path, 5 * RATE, night)
        case "light":
            film(path, 10 * RATE, light)
        case "still-night":
            cv2.imwrite(path, night(0, noisy=False, shake=False, walker=False))
        case "chart":
            cv2.imwrite(path, chart())
        case "code":
            cv2.imwrite(path, codes(text))
        case _:
            sys.exit(__doc__)


def shots(folder, clean=False, lamp=False):
    """Twelve shots, 1/15 s apart, in the form in which RecordShotsTest saves them."""
    import cv2
    os.makedirs(folder)
    for i in range(12):
        # The walker is in the middle of the picture during these shots.
        picture = night(60 + i * 2, noisy=not clean, walker=not clean)
        if lamp and i >= 6:
            picture = cv2.convertScaleAbs(picture, alpha=2)
        full = cv2.cvtColor(picture, cv2.COLOR_BGR2YCrCb)
        half = cv2.resize(full, (WIDTH // 2, HEIGHT // 2), interpolation=cv2.INTER_AREA)
        with open(f"{folder}/shot{i:02d}.yuv", "wb") as file:
            for part in (full[:, :, 0], half[:, :, 2], half[:, :, 1]):
                file.write(part.tobytes())
    with open(f"{folder}/about.txt", "w") as file:
        file.write(f"width={WIDTH}\nheight={HEIGHT}\nrotation=0\niso=6400\nshutterNs=66666666\ngain=4\nmostGain=4\n")


def rest(truth, photos):
    """Prints the noise of flat fields, the contrast of the lines, and the difference from the clean picture."""
    import cv2
    import numpy as np
    clean = cv2.imread(truth).astype(np.float32)
    for photo in photos:
        image = cv2.imread(photo).astype(np.float32)
        grey = image.mean(axis=2)
        flat = image[1080:1180, 1250:1550]
        noise = float((flat - cv2.GaussianBlur(flat, (0, 0), 25)).std())
        # The pictures may lie a few pixels apart, so the best overlap counts.
        a, b = cv2.GaussianBlur(clean.mean(axis=2), (0, 0), 1), cv2.GaussianBlur(grey, (0, 0), 1)
        (dx, dy), _ = cv2.phaseCorrelate(a, b)
        back = cv2.warpAffine(image, np.float32([[1, 0, -dx], [0, 1, -dy]]), (WIDTH, HEIGHT))
        far = np.sqrt(((back - clean)[60:-60, 60:-60] ** 2).mean(axis=2))
        lines = back[600:680, 240:360].mean(axis=(0, 2))
        print(f"{photo}: noise {noise:.1f}, lines {np.ptp(lines):.0f}, off by {far.mean():.1f} on average, "
              f"{(far > 25).mean() * 100:.2f} percent of the picture is wrong")


def frames(video):
    """Reads the number in every frame: how many are new, repeated, skipped or out of order."""
    import cv2
    probe = json.loads(subprocess.run(
        ["ffprobe", "-v", "error", "-show_entries", "stream=codec_type,codec_name,width,height,avg_frame_rate,duration"
         ":frame=best_effort_timestamp_time", "-select_streams", "v", "-of", "json", video],
        capture_output=True, text=True, check=True).stdout)
    times = [float(f["best_effort_timestamp_time"]) for f in probe["frames"] if "best_effort_timestamp_time" in f]
    source, numbers = cv2.VideoCapture(video), []
    with tempfile.TemporaryDirectory() as folder:
        n = 0
        while True:
            ok, image = source.read()
            if not ok:
                break
            scale = 720 / min(image.shape[:2])
            grey = cv2.cvtColor(cv2.resize(image, None, fx=scale, fy=scale, interpolation=cv2.INTER_AREA),
                                cv2.COLOR_BGR2GRAY)
            cv2.imwrite(f"{folder}/{n:05d}.pgm", grey)
            n += 1
        said = subprocess.run(["zbarimg", "-q", "--xml", "-Sdisable", "-Sqr.enable", *sorted(glob.glob(folder + "/*"))],
                              capture_output=True, text=True).stdout
        found = {int(i): int(v) for i, v in re.findall(r"/(\d{5})\.pgm'?.*?N(\d{5})", said, re.S)}
        numbers = [found.get(i) for i in range(n)]
    known = [v for v in numbers if v is not None]
    steps = [(b - a) % 300 for a, b in zip(known, known[1:])]
    gaps = [b - a for a, b in zip(times, times[1:])]
    s = probe["streams"][0]
    return {
        "size": f"{s['width']}x{s['height']}", "codec": s["codec_name"], "frames": n, "read": len(known),
        "seconds": round(times[-1] - times[0], 2), "per_second": round((len(times) - 1) / (times[-1] - times[0]), 2),
        "longest_gap": round(max(gaps), 3), "new": sum(0 < v < 15 for v in steps), "repeated": steps.count(0),
        "skipped": sum(v - 1 for v in steps if 1 < v < 15),
        # A pause in recording shows as a jump. Pauses of about 10 s, the length of the film, cannot be told apart.
        "jumps_in_seconds": [round(v / RATE, 1) for v in steps if v >= 15],
    }


def main(arguments):
    match arguments:
        case ["show", mode]:
            show(mode)
        case ["play"]:
            call(f"{SCENE}/setAnimationState", b"\x08\x01")
        case ["pause"]:
            call(f"{SCENE}/setAnimationState")
        case ["which"]:
            print(re.sub(rb"[^\x20-\x7e]+", b" ", call(f"{CONTROL}/getEnvironment")).decode())
        case ["draw", kind, path, *text]:
            draw(kind, path, " ".join(text))
        case ["shots", folder, *kind]:
            shots(folder, kind == ["clean"], kind == ["lamp"])
        case ["rest", truth, *photos] if photos:
            rest(truth, photos)
        case ["frames", *videos] if videos:
            for video in videos:
                print(video, json.dumps(frames(video)))
        case _:
            sys.exit(__doc__)


if __name__ == "__main__":
    main(sys.argv[1:])
