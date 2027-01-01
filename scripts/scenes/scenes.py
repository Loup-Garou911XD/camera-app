# SPDX-License-Identifier: GPL-3.0-or-later
"""Reads the downloaded all-round pictures as light, and draws what a phone's camera sees in them. Run with python3 -I."""
import os
os.environ.setdefault("OPENCV_IO_ENABLE_OPENEXR", "1")
import cv2
import numpy as np

BASE = os.environ.get("SCENES") or os.path.expanduser("~/android-build/real-scenes")
# name: (light, detail or None, exposure value of the place as a photographer would guess it, reference yaw)
SCENES = {
    "hotel": ("hotel_room_8k.exr", None, 8.0, 35),
    "street": ("wide_street_01_4k.exr", "wide_street_01.jpg", 14.5, 0),
    "alley": ("urban_alley_01_4k.exr", "urban_alley_01.jpg", 13.0, 0),
    "night": ("cobblestone_street_night_8k.hdr", None, 2.5, 0),
    "fire": ("fireplace_4k.exr", None, 3.0, 0),
}
FOCAL = 3.3 / 3.2 * 1856            # pixels, from the camera's own description
LONG, SHORT = 1856, 1392
BEND, DARK, VEIL = -0.015, 0.4, 0.006       # distortion and darkness of the corners, stray light: guesses
WIDE, HIGH = 8192, 1896                      # of the strip: a power of two, and 36 degrees up and down


def linear(srgb):
    return np.where(srgb <= 0.04045, srgb / 12.92, ((srgb + 0.055) / 1.055) ** 2.4).astype(np.float32)


def curve(light):
    light = np.clip(light, 0, 1)
    return np.where(light <= 0.0031308, light * 12.92, 1.055 * np.maximum(light, 1e-9) ** (1 / 2.4) - 0.055)


def load(name):
    """The scene as linear light, 8192 or 4096 wide, blue first."""
    light, detail, _, _ = SCENES[name]
    scene = np.maximum(cv2.imread(f"{BASE}/downloads/{light}", cv2.IMREAD_UNCHANGED)[:, :, :3].astype(np.float32), 0)
    if detail:
        # The published 8k picture has the fine detail, the smaller one the light. Only ratios come from the former.
        fine = linear(cv2.imread(f"{BASE}/downloads/{detail}").astype(np.float32) / 255) + 0.004
        scene = cv2.resize(scene, (fine.shape[1], fine.shape[0]), interpolation=cv2.INTER_LINEAR)
        ratio = fine / cv2.GaussianBlur(fine, (0, 0), 2.0)
        scene *= np.clip(ratio, 0.4, 2.5)
    return scene


def strip(name):
    """The scene wound around a cylinder, WIDE pixels all round, red first, with stray light in the lens."""
    scene = load(name)
    H, W = scene.shape[:2]
    k = WIDE / (2 * np.pi)
    rows = np.arctan((np.arange(HIGH, dtype=np.float32) - (HIGH - 1) / 2) / k)
    v = np.repeat(((rows / np.pi + 0.5) * H - 0.5)[:, None], WIDE, 1).astype(np.float32)
    u = np.repeat(((np.arange(WIDE, dtype=np.float32) + 0.5) * W / WIDE - 0.5)[None], HIGH, 0)
    light = cv2.remap(scene, u, v, cv2.INTER_LINEAR, borderMode=cv2.BORDER_WRAP)[:, :, ::-1]
    del scene, u, v
    # Light that is spread over the picture by the lens. Its share and width are guesses.
    small = cv2.resize(light, None, fx=1 / 8, fy=1 / 8, interpolation=cv2.INTER_AREA)
    small = cv2.copyMakeBorder(small, 0, 0, 160, 160, cv2.BORDER_WRAP)
    wide = (0.6 * cv2.GaussianBlur(small, (0, 0), 4) + 0.4 * cv2.GaussianBlur(small, (0, 0), 27))[:, 160:-160]
    return light * (1 - VEIL) + VEIL * cv2.resize(wide, (WIDE, HIGH))


def packed(light):
    """Nine bits for each colour and five for a common exponent, as struct unpack in scene.c reads them."""
    light = np.minimum(light, 65000)
    e = np.clip(np.floor(np.log2(np.maximum(light.max(2), 1e-9))) + 1, -15, 16).astype(np.int32)
    unit = np.exp2(e - 9.0).astype(np.float32)
    v = np.rint(light / unit[:, :, None]).astype(np.uint32)
    over = v.max(2) > 511
    e[over] += 1
    unit[over] *= 2
    v = np.minimum(np.rint(light / unit[:, :, None]).astype(np.uint32), 511)
    return v[:, :, 0] | v[:, :, 1] << 9 | v[:, :, 2] << 18 | (e + 15).astype(np.uint32) << 27


def seen(light, yaw, pitch=0, roll=0, step=1):
    """What an upright phone sees in a strip, with dark corners and the bend of the lens. step=8 is a small preview."""
    ys, xs = np.mgrid[0:LONG:step, 0:SHORT:step].astype(np.float32)
    x, y = xs + (step - 1) / 2 - (SHORT - 1) / 2, ys + (step - 1) / 2 - (LONG - 1) / 2
    r2 = (x * x + y * y) / ((SHORT - 1) ** 2 + (LONG - 1) ** 2) * 4
    grow = (1 - BEND * r2) / FOCAL
    x, y = x * grow, y * grow
    a, b, c = np.radians([yaw, pitch, roll])
    x, y = x * np.cos(c) - y * np.sin(c), x * np.sin(c) + y * np.cos(c)
    down, ahead = y * np.cos(b) - np.sin(b), np.cos(b) + y * np.sin(b)
    k = WIDE / (2 * np.pi)
    u = (np.arctan2(x, ahead) + a + np.pi) * k - 0.5
    v = down / np.hypot(x, ahead) * k + HIGH / 2 - 0.5
    picture = cv2.remap(light, (u % WIDE).astype(np.float32), v.astype(np.float32), cv2.INTER_LINEAR,
                        borderMode=cv2.BORDER_WRAP)
    return (picture * (1 - DARK * r2)[:, :, None])[:, :, ::-1]


def exposure(name, light, pitch, roll, full):
    """How many electrons a second a value of 1 gives, and what automatic exposure chooses every 10 degrees, in seconds."""
    small = cv2.blur(light, (9, 9))
    _, _, ev, reference = SCENES[name]
    # At the reference direction, correct exposure is what a light meter says for this place: 2^EV = 2.8^2 / t.
    gain = meter(seen(small, reference, step=8)) * full / (2.8 ** 2 / 2 ** ev)
    table = [meter(seen(small, yaw, pitch, roll, step=8)) * full / gain for yaw in range(-180, 180, 10)]
    return gain, table + table[:1]


def walker(light, yaw, speed):
    """A drawn person in a coat, in eight phases of a step, lit by the scene. Returns the pictures and their place."""
    k, scale, phases = WIDE / (2 * np.pi), 2, 8
    metre = k / 4 * scale                       # four metres away, drawn twice as large
    high, wide = int(1.9 * metre), int(1.0 * metre)
    at = int((yaw / 360 + 0.5) * WIDE)
    around = np.take(light, range(at - 600, at + 600), 1, mode="wrap")[HIGH // 2 - 100:HIGH // 2 + 500]
    lamp = np.median(around.reshape(-1, 3), 0) * 1.6
    cloth = cv2.GaussianBlur(np.random.default_rng(2).standard_normal((high, wide), np.float32), (0, 0), 1.2)
    cloth = 1 + 0.12 * cloth / cloth.std()
    out = []
    for phase in range(phases):
        t = 2 * np.pi * phase / phases
        cover, colour = np.zeros((high, wide), np.uint8), np.zeros((high, wide, 3), np.float32)

        def limb(points, width, paint):
            px = [(int((0.5 + x) * metre), int((1.82 - y) * metre)) for x, y in points]
            for canvas, value in ((cover, 255), (colour, paint)):
                cv2.polylines(canvas, [np.int32(px)], False, value, max(1, int(width * metre)), cv2.LINE_AA)

        coat, trousers, skin, shoe, bag = (.10, .13, .24), (.05, .05, .07), (.55, .38, .29), (.03, .03, .03), (.45, .08, .06)
        rise = 0.02 * np.cos(2 * t)
        for sign in (-1, 1):
            swing = sign * np.sin(t)
            bend = max(0, sign * np.cos(t)) * 0.12
            knee, foot = (0.17 * swing + bend, 0.48), (0.33 * swing - bend * .6, 0.07 + bend * .6)
            limb([(0, 0.92 + rise), knee, foot], 0.13, trousers)
            limb([foot, (foot[0] + 0.14, foot[1] - 0.02)], 0.09, shoe)
            limb([(0, 1.40 + rise), (-0.13 * swing, 1.14 + rise), (-0.22 * swing + .06, 0.93 + rise)], 0.10, coat)
            limb([(-0.22 * swing + .06, 0.92 + rise), (-0.22 * swing + .08, 0.89 + rise)], 0.07, skin)
        limb([(0, 1.40 + rise), (0, 0.85 + rise)], 0.30, coat)
        limb([(-0.16, 1.32 + rise), (-0.16, 1.02 + rise)], 0.16, bag)
        limb([(0.01, 1.48 + rise), (0.02, 1.56 + rise)], 0.11, skin)
        limb([(0.02, 1.62 + rise), (0.02, 1.66 + rise)], 0.19, skin)
        limb([(-0.01, 1.68 + rise), (-0.03, 1.70 + rise)], 0.18, (.06, .04, .03))
        light_from_side = np.linspace(1.35, 0.6, wide, dtype=np.float32)[None] * cloth
        colour *= (light_from_side[:, :, None] * lamp).astype(np.float32)
        a = cover.astype(np.float32)[:, :, None] / 255
        both = np.concatenate([colour, a], 2)           # the anti-aliased colour already is colour times cover
        out.append(cv2.resize(both, (wide // scale, high // scale), interpolation=cv2.INTER_AREA).astype(np.float16))
    h, w = out[0].shape[:2]
    pace = 1.3 / 4 * k * speed
    start = (at - 32 / 360 * WIDE) % WIDE
    place = (w, h, phases, float(start), float(HIGH / 2 + 1.6 * k / 4 - 1.82 * k / 4), pace, 5.0, 8.0 * speed)
    return np.stack(out).tobytes(), place


def meter(light, goal=0.46):
    """Blue first. The factor that brings a centre-weighted mean of the finished picture to the goal, like a usual phone."""
    grey = cv2.resize(light, (96, 128), interpolation=cv2.INTER_AREA) @ np.float32([0.0722, 0.7152, 0.2126])
    y, x = np.mgrid[-1:1:128j, -1:1:96j]
    weight = np.exp(-(x * x + y * y))
    low, high = -20.0, 20.0
    for _ in range(40):
        middle = (low + high) / 2
        value = (curve(grey * 2 ** middle) * weight).sum() / weight.sum()
        low, high = (middle, high) if value < goal else (low, middle)
    return 2 ** low
