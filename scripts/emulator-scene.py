#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Gives the emulated cameras a scene of our own and moves the phone in it. See docs/devices/emulator.md.

emulator-scene.py panorama FILE.png   draws a level yellow horizon, upright lines, and a red mark on one side
emulator-scene.py room FILE.png       draws numbered posts every 10 degrees, texture and a level horizon (needs OpenCV)
emulator-scene.py sweep FROM TO SECONDS [Z]   turns Y evenly from FROM to TO, to the left as it grows, at a tilt of Z
emulator-scene.py turn X Y Z          turns the phone, in degrees; Y to the left, Z like a picture on a wall
emulator-scene.py gravity Z           makes only the acceleration sensor report a tilt of Z degrees
emulator-scene.py angle PHOTO...      measures how far the horizon is off level (needs ImageMagick)
"""
import glob
import math
import os
import re
import struct
import subprocess
import sys
import time
import zlib


def panorama(path):
    width, height = 4096, 2048
    rows = []
    for y in range(height):
        latitude = (0.5 - y / height) * 180
        ground = (150, 170, 190) if latitude > 0 else (70, 90, 110)
        row = bytearray(bytes(ground) * width)
        if abs(latitude) < 60:
            for x in range(0, width, 256):
                row[x * 3:(x + 10) * 3] = bytes((255, 255, 255)) * 10
        if abs(latitude) < 0.5:
            row = bytearray(bytes((255, 220, 0)) * width)
        if 5 < latitude < 15:
            row[1000 * 3:1100 * 3] = bytes((220, 30, 30)) * 100
        rows.append(b"\0" + bytes(row))

    def chunk(kind, data):
        return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data))

    header = struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0)
    with open(path, "wb") as file:
        file.write(b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", header))
        file.write(chunk(b"IDAT", zlib.compress(b"".join(rows), 6)) + chunk(b"IEND", b""))


def room(path):
    import cv2
    import numpy as np

    width, height = 7200, 3600
    noise = np.random.default_rng(1)
    picture = np.zeros((height, width, 3), np.float32)
    picture[:height // 2] = (200, 180, 160)
    picture[height // 2:] = (110, 100, 90)
    for size, strength in ((9, 18), (36, 26), (120, 20)):
        spots = noise.random((height // size, width // size), np.float32)
        spots[:, -1] = spots[:, 0]
        picture += strength * (cv2.resize(spots, (width, height), interpolation=cv2.INTER_CUBIC)[..., None] - 0.5)
    picture = np.clip(picture, 0, 255).astype(np.uint8)
    for number in range(36):
        x = number * 200 + 100
        cv2.rectangle(picture, (x - 6, 900), (x + 6, 2700), (30, 30, 30), -1)
        for y in (1300, 1720, 2200):
            cv2.putText(picture, f"{number:02d}", (x + 16, y), cv2.FONT_HERSHEY_SIMPLEX, 3, (20, 20, 160), 9)
    picture[height // 2 - 5:height // 2 + 5] = (0, 220, 255)
    cv2.imwrite(path, picture)


def sweep(first, last, seconds, tilt):
    start = time.monotonic()
    while (passed := time.monotonic() - start) < seconds:
        turn(0, first + (last - first) * passed / seconds, tilt)
    turn(0, last, tilt)


def turn(x, y, z):
    """Calls setPhysicalModel(ROTATION) on the emulator's control port, which listens only on this computer."""
    running = glob.glob(f"/run/user/{os.getuid()}/avd/running/pid_*.ini")
    if not running:
        sys.exit("No emulator is running")
    with open(max(running, key=os.path.getmtime)) as file:
        details = dict(line.strip().split("=", 1) for line in file if "=" in line)
    angles = struct.pack("<3f", x, y, z)
    # Written by hand to avoid a dependency: target = ROTATION, value = three packed floats.
    message = b"\x08\x01\x1a" + bytes([len(angles) + 2]) + b"\x0a" + bytes([len(angles)]) + angles
    url = f"http://127.0.0.1:{details['grpc.port']}/android.emulation.control.EmulatorController/setPhysicalModel"
    answer = subprocess.run(
        ["curl", "-s", "-m", "5", "--http2-prior-knowledge", "-D", "-", "-o", os.devnull, "--data-binary", "@-",
         "-H", "content-type: application/grpc", "-H", "te: trailers",
         "-H", f"authorization: Bearer {details.get('grpc.token', '')}", url],
        input=b"\0" + struct.pack(">I", len(message)) + message, capture_output=True,
    )
    if b"grpc-status: 0" not in answer.stdout:
        sys.exit("The emulator refused: " + answer.stdout.decode(errors="replace"))


def gravity(z):
    a = math.radians(z)
    value = f"{9.81 * math.sin(a):.3f}:{9.81 * math.cos(a):.3f}:0"
    subprocess.run(["adb", "-e", "emu", "sensor", "set", "acceleration", value], check=True)


def angle(path):
    pixels = subprocess.run(["magick", path, "-auto-orient", "-resize", "480x480", "-depth", "8", "txt:-"],
                            capture_output=True, text=True, check=True).stdout
    points = []
    for match in re.finditer(r"^(\d+),(\d+): \((\d+),(\d+),(\d+)", pixels, re.M):
        x, y, red, green, blue = map(int, match.groups())
        if red > 200 and green > 170 and blue < 110:
            points.append((x, y))
    if len(points) < 50:
        return "no horizon found"
    mx = sum(p[0] for p in points) / len(points)
    my = sum(p[1] for p in points) / len(points)
    xx = sum((p[0] - mx) ** 2 for p in points)
    yy = sum((p[1] - my) ** 2 for p in points)
    xy = sum((p[0] - mx) * (p[1] - my) for p in points)
    return f"{math.degrees(0.5 * math.atan2(2 * xy, xx - yy)):+.1f} degrees"


def main(arguments):
    match arguments:
        case ["panorama", path]:
            panorama(path)
        case ["room", path]:
            room(path)
        case ["sweep", first, last, seconds, *tilt] if len(tilt) < 2:
            sweep(float(first), float(last), float(seconds), float(*tilt))
        case ["turn", x, y, z]:
            turn(float(x), float(y), float(z))
        case ["gravity", z]:
            gravity(float(z))
        case ["angle", *photos] if photos:
            for photo in photos:
                print(photo, angle(photo))
        case _:
            sys.exit(__doc__)


if __name__ == "__main__":
    main(sys.argv[1:])
