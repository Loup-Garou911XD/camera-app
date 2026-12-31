#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Changes the light and the picture of the camera made by "-camera-back emulated", which has manual exposure and RAW.

That camera draws a house of 20x20 tiles inside Android. This writes new values into the memory of its running
process, so no file is changed, and a restart of the process or of the emulator brings the old scene back.

emulator-light.py sun LUX           how bright the day is: 100000 as usual, 400 at sunset, 1 by moonlight
emulator-light.py tiles FILE        20 lines of 20 letters, shown the next time that a camera is opened:
                                    k black, w white, g grey, d dark grey, r red, n green, b blue, y yellow
emulator-light.py walk SECONDS      moves a white pillar through the picture while a camera is open
emulator-light.py lenses two        replaces the front camera by a second back lens with half the focal length
emulator-light.py restore           takes all of this back by restarting Android's camera process

Needs a system image without the Play Store, because it uses "adb root".
"""
import json
import os
import re
import struct
import subprocess
import sys
import tempfile

ADB = ["adb", "-s", os.environ.get("ANDROID_SERIAL", "emulator-5554")]
LIBRARY = "libgooglecamerahwl_impl.so"
PROCESS = "camera.provider"
NUM_CHANNELS = 7            # each tile holds 7 times the number of its material
# x, y and brightness of each material. All lie in the shade, so that only the tile decides. Brighter than about
# 0.45 overflows inside the camera and comes out dark.
MATERIALS = [("k", (.3127, .3290, .0002)), ("d", (.3127, .3290, .02)), ("g", (.3127, .3290, .08)),
             ("w", (.3127, .3290, .35)), ("r", (.60, .34, .06)), ("n", (.31, .57, .12)), ("b", (.17, .10, .025)),
             ("y", (.42, .49, .25))]


def shell(command):
    return subprocess.run([*ADB, "shell", command], capture_output=True, text=True, check=True).stdout


class Memory:
    def __init__(self):
        if not is_emulator():
            sys.exit("Only for an emulator")
        subprocess.run([*ADB, "root"], check=True, capture_output=True)
        subprocess.run([*ADB, "wait-for-device"], check=True)
        for line in shell(f"grep -l {LIBRARY} /proc/[0-9]*/maps 2>/dev/null || true").split():
            self.pid = line.split("/")[2]
            if PROCESS in shell(f"tr '\\0' ' ' < /proc/{self.pid}/cmdline"):
                break
        else:
            sys.exit("The camera process was not found")
        self.maps = []
        for line in shell(f"grep {LIBRARY} /proc/{self.pid}/maps").splitlines():
            span, _, offset, _, _, path = line.split(None, 5)
            start, end = (int(x, 16) for x in span.split("-"))
            self.maps.append((start, end, int(offset, 16)))
            self.path = path.strip()
        with tempfile.NamedTemporaryFile() as file:
            subprocess.run([*ADB, "pull", self.path, file.name], check=True, capture_output=True)
            with open(file.name, "rb") as copy:
                self.library = copy.read()

    def address(self, pattern, name):
        found = [m.start() for m in re.finditer(re.escape(pattern), self.library)]
        if len(found) != 1:
            sys.exit(f"{name}: found {len(found)} times, this system image is different")
        for start, end, offset in self.maps:
            if offset <= found[0] < offset + end - start:
                return start + found[0] - offset
        sys.exit(f"{name} is not in memory")

    def write(self, address, data):
        with tempfile.NamedTemporaryFile() as file:
            file.write(data)
            file.flush()
            subprocess.run([*ADB, "push", file.name, "/data/local/tmp/light"], check=True, capture_output=True)
        shell(f"dd if=/data/local/tmp/light of=/proc/{self.pid}/mem bs=1 seek={address} conv=notrunc 2>/dev/null; "
              "rm /data/local/tmp/light")


def is_emulator():
    return shell("getprop ro.boot.qemu").strip() == "1"


SUNLIGHT = struct.pack("<12f", 0, 0, 0, 4, *[100000] * 5, 400, 4, 0)
COLOURS = struct.pack("<6f", .3688, .4501, .1329, .3688, .4501, .1329)
FLAGS = bytes([0, 2, 2, 2, 2, 2, 2, 1, 1, 4, 1])
SKY = bytes([9 * NUM_CHANNELS]) * 128


def sun(lux):
    memory = Memory()
    memory.write(memory.address(SUNLIGHT, "sunlight"), struct.pack("<12f", *[lux] * 12))


def tiles(path):
    with open(path) as file:
        letters = [c for line in file for c in line.strip()]
    order = [name for name, _ in MATERIALS]
    if len(letters) != 400 or set(letters) - set(order):
        sys.exit("Needs 20 lines of 20 letters out of " + "".join(order))
    memory = Memory()
    memory.write(memory.address(COLOURS, "colours"), b"".join(struct.pack("<3f", *c) for _, c in MATERIALS))
    memory.write(memory.address(FLAGS, "flags"), bytes([2]) * len(FLAGS))
    memory.write(memory.address(SKY, "scene"), bytes(order.index(c) * NUM_CHANNELS for c in letters))


def turned(scene):
    """The scene in the four rotations and in the order in which the camera keeps them, for a back camera."""
    size = 20
    left = bytes(scene[j * size + i] for i in range(size - 1, -1, -1) for j in range(size))
    right = bytes(scene[j * size + i] for i in range(size) for j in range(size - 1, -1, -1))
    return scene + left + scene[::-1] + right


def walk(seconds):
    memory = Memory()
    known = memory.address(SKY, "scene")
    scene = subprocess.run([*ADB, "exec-out", f"dd if=/proc/{memory.pid}/mem bs=1 skip={known} count=400 2>/dev/null"],
                           capture_output=True, check=True).stdout
    places = []
    for line in shell(f"grep -E ' rw-p .*(scudo|heap)|rw-p 00000000 00:00 0 *$' /proc/{memory.pid}/maps").splitlines():
        start, end = (int(x, 16) for x in line.split()[0].split("-"))
        part = subprocess.run([*ADB, "exec-out", f"dd if=/proc/{memory.pid}/mem bs=4096 skip={start // 4096} "
                               f"count={(end - start) // 4096} 2>/dev/null"], capture_output=True).stdout
        places += [start + m.start() for m in re.finditer(re.escape(turned(scene)), part)]
    if not places:
        sys.exit("No open camera with this scene")
    white = max(range(len(MATERIALS)), key=lambda i: MATERIALS[i][1][2]) * NUM_CHANNELS
    steps = b""
    for x in range(-2, 21):
        moved = bytearray(scene)
        for y in range(20):
            for column in (x, x + 1):
                if 0 <= column < 20:
                    moved[y * 20 + column] = white
        steps += turned(bytes(moved))
    steps = steps[:-1600] + turned(scene)
    with tempfile.NamedTemporaryFile() as file:
        file.write(steps)
        file.flush()
        subprocess.run([*ADB, "push", file.name, "/data/local/tmp/walk"], check=True, capture_output=True)
    count = len(steps) // 1600
    writes = "; ".join(f"dd if=/data/local/tmp/walk of=/proc/{memory.pid}/mem bs=1600 skip=$i count=1 oflag=seek_bytes "
                       f"seek={place} conv=notrunc 2>/dev/null" for place in places)
    print(f"{len(places)} open scenes")
    shell(f"i=0; while [ $i -lt {count} ]; do {writes}; sleep {seconds / count:.3f}; i=$((i+1)); done; "
          "rm /data/local/tmp/walk")


CONFIG = "/vendor/etc/config/emu_camera_%s.json"


def camera_file(name):
    text = shell(f"cat {CONFIG % name}")
    return json.loads(re.sub(r",(\s*[\]}])", r"\1", text))       # Android's own files have commas too many


def second_lens():
    """Lays another description over the front camera's until the emulator restarts."""
    memory = Memory()
    unmount()
    lens = camera_file("back")
    lens["android.lens.info.availableFocalLengths"] = ["1.65"]
    with tempfile.NamedTemporaryFile("w") as file:
        json.dump(lens, file)
        file.flush()
        subprocess.run([*ADB, "push", file.name, "/data/local/tmp/front.json"], check=True, capture_output=True)
    shell("cd /data/local/tmp; chmod 644 front.json; chcon u:object_r:vendor_configs_file:s0 front.json; "
          f"mount -o bind /data/local/tmp/front.json {CONFIG % 'front'}; kill {memory.pid}")


def unmount():
    shell(f"umount {CONFIG % 'front'} 2>/dev/null; rm -f /data/local/tmp/front.json")


def main(arguments):
    match arguments:
        case ["sun", lux]:
            sun(float(lux))
        case ["tiles", path]:
            tiles(path)
        case ["walk", seconds]:
            walk(float(seconds))
        case ["lenses", "two"]:
            second_lens()
        case ["restore"]:
            memory = Memory()
            unmount()
            shell(f"kill {memory.pid}")
        case _:
            sys.exit(__doc__)


if __name__ == "__main__":
    main(sys.argv[1:])
