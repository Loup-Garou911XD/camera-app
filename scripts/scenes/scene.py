#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Puts a real place in front of the emulated camera that has manual exposure, RAW, night and HDR photos.

scene.py show SCENE YAW [option=value...]   everything needed, also right after the emulator was started
scene.py turn YAW [PITCH ROLL]              turns the phone, and its sensors, to a known direction
scene.py sweep FROM TO SECONDS              turns it evenly; prints when it starts, in the camera's own time
scene.py truth FILE.png [ae=MS]             what the camera should see now, without noise, shake and walker
scene.py off                                the usual camera again
scene.py scenes                             lists the places

Options of show, with their usual values:
  pitch=0 roll=0      the phone's tilt in degrees; roll=90 is landscape
  dim=0               makes the place darker by so many stops, and automatic exposure follows
  shake=1             the hand: 0 is a tripod, 2 a nervous one. The turning sensor feels it too
  feel=               what the turning sensor feels, if it is not to agree with shake
  walk=0              1 lets somebody walk through every five seconds, 4 m away, 2 twice as fast
  noise=1             0 is a sensor without noise
  ae=                 fixes the automatic exposure, in milliseconds at ISO 100

The emulator must run with "-camera-back emulated" and an image without the Play Store ("adb root" is used). Nothing
is written to its disk: all is gone after a restart. Needs gcc, numpy and OpenCV. The pictures are downloaded by
fetch.py into $SCENES/downloads; SCENES is ~/android-build/real-scenes if it is not set. See docs/devices/emulator.md.
"""
import glob
import hashlib
import json
import os
import re
import struct
import subprocess
import sys
import tempfile
import time

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
sys.dont_write_bytecode = True      # nothing new in the repository
BASE = os.environ.get("SCENES") or os.path.expanduser("~/android-build/real-scenes")
os.environ["OPENCV_IO_ENABLE_OPENEXR"] = "1"

ADB = ["adb", "-s", os.environ.get("ANDROID_SERIAL", "emulator-5554")]
LIBRARY = "/vendor/lib64/libgooglecamerahwl_impl.so"
HASH = "9944edd10bdc9eaa4a54db913f412b877f6155c5acfbb8bc29a9afc9c78bab88"
CONFIG = "/vendor/etc/config/emu_camera_%s.json"
FOLDER = "/dev/scene"               # in memory only
APP = "io.github.loupgarou911xd.camera.debug"
SIZE = 88 << 20                     # of the whole file, always, since the camera keeps it mapped
FULL = 2000                         # electrons at which this camera is full at ISO 100
STATE = os.path.join(BASE, "state.json")
USUAL = dict(pitch=0, roll=0, dim=0, shake=1, walk=0, noise=1, ae=0, feel=-1)


def shell(command, check=True):
    return subprocess.run([*ADB, "shell", command], capture_output=True, text=True, check=check).stdout


def process():
    for line in shell(f"grep -l {os.path.basename(LIBRARY)} /proc/[0-9]*/maps 2>/dev/null || true").split():
        pid = line.split("/")[2]
        if "camera.provider" in shell(f"tr '\\0' ' ' < /proc/{pid}/cmdline", check=False):
            return pid
    return None


def restart_camera():
    """Android starts the camera process again by itself."""
    old = process()
    if old:
        shell(f"kill {old}")
    for _ in range(60):
        time.sleep(0.5)
        new = process()
        if new and new != old:
            time.sleep(3)
            return new
    sys.exit("The camera process did not come back")


def emulator_details():
    """What the running emulator with this serial wrote about itself, among it how to control it."""
    found = []
    for path in glob.glob(f"/run/user/{os.getuid()}/avd/running/pid_*.ini"):
        with open(path) as file:
            details = dict(line.strip().split("=", 1) for line in file if "=" in line)
        if f"emulator-{details.get('port.serial')}" == ADB[2]:
            found.append((os.path.getmtime(path), details))
    if not found:
        sys.exit(f"Refused: no running emulator on this computer has the serial {ADB[2]}")
    return max(found, key=lambda one: one[0])[1]


def check_emulator():
    """Only asks. Every command that touches a device comes through here first."""
    if subprocess.run([*ADB, "get-state"], capture_output=True, text=True).stdout.strip() != "device":
        sys.exit("Refused: no emulator " + ADB[2])
    if shell("getprop ro.boot.qemu").strip() != "1":
        sys.exit("Refused: this is not an emulator")
    emulator_details()


def refuse_others():
    """Looks before it changes anything."""
    check_emulator()
    if shell("getprop ro.debuggable").strip() != "1":
        sys.exit("Refused: this image does not allow adb root")
    was_root = shell("id -u").strip() == "0"
    if not was_root:
        subprocess.run([*ADB, "root"], check=True, capture_output=True)
        time.sleep(1)
        subprocess.run([*ADB, "wait-for-device"], check=True)
    # Only root may read the library.
    found = shell(f"sha256sum {LIBRARY} 2>/dev/null", check=False)[:64]
    if found != HASH:
        if not was_root:
            unroot()
        sys.exit(f"Refused: this system image has another camera library ({found[:12] or 'none'} instead of {HASH[:12]}). "
                 "The addresses in scene.ld fit only the image that this was made for.")
    return was_root


def unroot():
    subprocess.run([*ADB, "unroot"], capture_output=True)
    time.sleep(1)
    subprocess.run([*ADB, "wait-for-device"], check=True)


def build(folder):
    flags = ("-Os -msse4.2 -mf16c -mno-avx2 -ffreestanding -fno-stack-protector -fno-asynchronous-unwind-tables "
             "-fcf-protection=none -fpie -ffast-math -ffunction-sections").split()
    subprocess.run(["gcc", *flags, "-c", f"{HERE}/scene.c", "-o", f"{folder}/s.o"], check=True)
    subprocess.run(["ld", "-static", "--no-warn-rwx-segments", "-e", "0", "-T", f"{HERE}/scene.ld", f"{folder}/s.o",
                    "-o", f"{folder}/s.elf"], check=True)
    parts = {}
    for name, start in ((".a", 0x5EC40), (".b", 0x5F315), (".c", 0x5F445), (".d", 0x6AAC0), (".e", 0x4A6D5)):
        subprocess.run(["objcopy", "-O", "binary", "-j", name, f"{folder}/s.elf", f"{folder}/part"], check=True)
        with open(f"{folder}/part", "rb") as file:
            parts[start] = file.read()
    names = {}
    for line in subprocess.run(["nm", f"{folder}/s.elf"], capture_output=True, text=True, check=True).stdout.splitlines():
        names[line.split()[2]] = int(line.split()[0], 16)
    assert names["calculate"] == 0x5EC40
    for at, to in ((0x5F310, "across"), (0x5F440, "down"), (0x4A6D0, "expose")):
        parts[at] = b"\xe9" + struct.pack("<i", names[to] - at - 5)
    parts[0x5F290] = bytes.fromhex("89b7a40600008997a8060000c3")     # SetReadoutPixel only remembers x and y
    # ProcessYUV420 draws 20 lines and enlarges them, since its usual scene has no more. Now it reads every pixel.
    parts[0x5C369] = parts[0x5C384] = b"\x90\x90"
    # CaptureYUV420 cuts colour differences off instead of rounding them, which makes dark places green.
    parts[0x5CF63] = parts[0x5CF7A] = b"\x08"
    return parts


def install(was_root):
    """Changes the camera process, unless that has been done already. Returns whether anything was changed."""
    with tempfile.TemporaryDirectory() as folder:
        parts = build(folder)
        pid = process() or restart_camera()
        base = min(int(line.split("-")[0], 16) for line in
                   shell(f"grep {os.path.basename(LIBRARY)} /proc/{pid}/maps").splitlines())

        def read(pid, at, count):
            return subprocess.run([*ADB, "exec-out", f"dd if=/proc/{pid}/mem bs=1 skip={at} count={count} 2>/dev/null"],
                                  capture_output=True).stdout
        if all(read(pid, base + start, len(data)) == data for start, data in parts.items()):
            return False
        shell(f"am force-stop {APP}; setenforce 0; mkdir -p {FOLDER}; chmod 755 {FOLDER}" +
              ("" if was_root else f"; touch {FOLDER}/unroot"))
        # The library promises photos of at most 300 kB, and then fails to take any with real detail. The larger
        # limit lies over the old description until the restart, and is read when the process starts.
        for name in ("back", "front"):
            place = CONFIG % name
            shell(f"grep -q 8000000 {place} || {{ sed 's/\"300000\"/\"8000000\"/' {place} > {FOLDER}/{name}.json && "
                  f"chmod 644 {FOLDER}/{name}.json && mount -o bind {FOLDER}/{name}.json {place}; }}")
        pid = restart_camera()
        base = min(int(line.split("-")[0], 16) for line in
                   shell(f"grep {os.path.basename(LIBRARY)} /proc/{pid}/maps").splitlines())
        # The jumps, which are the shortest parts, come last, so that nothing leads into code that is not there yet.
        for start, data in sorted(parts.items(), key=lambda part: -len(part[1])):
            with open(f"{folder}/piece", "wb") as file:
                file.write(data)
            subprocess.run([*ADB, "push", f"{folder}/piece", f"{FOLDER}/piece"], check=True, capture_output=True)
            shell(f"dd if={FOLDER}/piece of=/proc/{pid}/mem bs=1 seek={base + start} conv=notrunc 2>/dev/null", False)
            if read(pid, base + start, len(data)) != data:
                shell(f"kill {pid}")
                sys.exit(f"Could not write at {start:x}. The camera was restarted unchanged.")
        shell(f"rm {FOLDER}/piece")
    return True


def off(was_root):
    back = not was_root or shell(f"[ -e {FOLDER}/unroot ] && echo yes", False).strip() == "yes"
    shell(f"am force-stop {APP}")
    for name in ("back", "front"):
        shell(f"umount {CONFIG % name} 2>/dev/null", False)
    restart_camera()
    names = " ".join(f"{FOLDER}/{name}" for name in ("scene.bin", "head", "back.json", "front.json", "unroot"))
    shell(f"rm -f {names}; rmdir {FOLDER}; setenforce 1", False)
    model(0, 0, 0)
    time.sleep(1)
    if not at_rest():
        feel(0)
        if not at_rest():
            print("The turning sensor is not at rest; a restart of the emulator puts that right")
    if os.path.exists(STATE):
        os.remove(STATE)
    if back:
        unroot()
    print("The usual camera is back")


def model(yaw, pitch, roll):
    """Turns the emulator's phone, so that its sensors agree with the picture."""
    details = emulator_details()
    angles = struct.pack("<3f", pitch, -yaw, -roll)
    message = b"\x08\x01\x1a" + bytes([len(angles) + 2]) + b"\x0a" + bytes([len(angles)]) + angles
    subprocess.run(["curl", "-s", "-m", "5", "--http2-prior-knowledge", "-o", os.devnull, "--data-binary", "@-",
                    "-H", "content-type: application/grpc", "-H", "te: trailers",
                    "-H", f"authorization: Bearer {details.get('grpc.token', '')}",
                    f"http://127.0.0.1:{details['grpc.port']}/android.emulation.control.EmulatorController/setPhysicalModel"],
                   input=b"\0" + struct.pack(">I", len(message)) + message, capture_output=True)


def feel(shake):
    """The turning sensor of a held phone never rests. A steady value is enough for the app to see that."""
    v = 0.04 * shake
    subprocess.run([*ADB, "emu", "sensor", "set", "gyroscope", f"{v}:{v / 2}:{v / 4}"], capture_output=True)


def at_rest():
    said = subprocess.run([*ADB, "emu", "sensor", "get", "gyroscope"], capture_output=True, text=True).stdout
    value = re.search(r"gyroscope = (\S+)", said)
    return bool(value) and all(abs(float(v)) < 1e-4 for v in value[1].split(":"))


def head(state):
    """The first page of the file. Its layout is struct Head in scene.c."""
    import numpy as np
    import scenes
    s = state
    turn = np.float32(s["shake"]) * np.float32([[.005, .0035, .0006], [.006, .0028, .0005]])
    freq = np.float32([[.31, 1.3, 7.1], [.23, 1.7, 8.3]])
    data = struct.pack("<d8f", s["start"], s["seconds"], np.radians(s["yaw"]), np.radians(s["turn"]),
                       np.radians(s["pitch"]), np.radians(s["roll"]), s["gain"], .25 * s["noise"] ** 2, .8 * s["noise"])
    data += turn.tobytes() + freq.tobytes()
    data += struct.pack("<5f", scenes.FOCAL, scenes.BEND, scenes.DARK, .015, 1 / 15) + struct.pack("<37f", *s["table"])
    data += struct.pack("<5i5f3I", scenes.WIDE, s["height"], *s["walker"], 4096, 4096 + 4 * 65536,
                        4096 + 4 * 65536 + 4 * scenes.WIDE * s["height"])
    return data.ljust(4096, b"\0")


def send_head(state):
    with tempfile.NamedTemporaryFile() as file:
        file.write(head(state))
        file.flush()
        subprocess.run([*ADB, "push", file.name, f"{FOLDER}/head"], check=True, capture_output=True)
    shell(f"dd if={FOLDER}/head of={FOLDER}/scene.bin conv=notrunc bs=4096 2>/dev/null")
    with open(STATE, "w") as file:
        json.dump(state, file)


def load_state():
    if not os.path.exists(STATE):
        sys.exit("Show a scene first")
    with open(STATE) as file:
        return json.load(file)


def show(name, yaw, options):
    import numpy as np
    import scenes
    if name not in scenes.SCENES:
        sys.exit("Unknown scene. There are: " + ", ".join(scenes.SCENES))
    if set(options) - set(USUAL):
        sys.exit("Unknown option: " + ", ".join(set(options) - set(USUAL)))
    # All that can be wrong without the emulator is looked at before the camera is changed.
    missing = [picture for picture in scenes.SCENES[name][:2]
               if picture and not os.path.isfile(f"{BASE}/downloads/{picture}")]
    if missing:
        sys.exit(f"Missing in {BASE}/downloads: {', '.join(missing)}. Run python3 -I {HERE}/fetch.py first.")
    state = {**USUAL, **{k: float(v) for k, v in options.items()}, "scene": name, "yaw": yaw}
    state.update(start=0., seconds=1., turn=0.)
    if install(refuse_others()):
        print("The camera process was changed")
    strip = scenes.strip(name)
    gain, table = scenes.exposure(name, strip, state["pitch"], state["roll"], FULL)
    state["gain"] = gain / 2 ** state["dim"]
    state["table"] = [state["ae"] / 1000 if state["ae"] else t * 2 ** state["dim"] for t in table]
    state["height"] = strip.shape[0]
    state["walker"] = (0, 0, 0, 0., 0., 0., 1., 0.)
    sprite = b""
    if state["walk"]:
        sprite, state["walker"] = scenes.walker(strip, yaw, state["walk"])
    with tempfile.NamedTemporaryFile(dir=BASE) as file:
        file.write(head(state) + np.random.default_rng(1).standard_normal(65536, np.float32).tobytes())
        file.write(scenes.packed(strip).tobytes())
        file.write(sprite)
        file.flush()
        if file.tell() > SIZE:
            sys.exit("The scene is too large")
        # The first time, the file gets its full size. Later it is changed in place.
        shell(f"[ -e {FOLDER}/scene.bin ] || truncate -s {SIZE} {FOLDER}/scene.bin")
        with open(file.name, "rb") as copy:
            subprocess.run([*ADB, "exec-in", f"cat 1<>{FOLDER}/scene.bin"], stdin=copy, check=True)
        want = file.tell()
        with open(file.name, "rb") as copy:
            wanted = hashlib.sha256(copy.read()).hexdigest()
    # The sending ends a little before the emulator has written everything.
    for _ in range(10):
        if shell(f"head -c {want} {FOLDER}/scene.bin | sha256sum")[:64] == wanted:
            break
        time.sleep(0.5)
    else:
        sys.exit("The picture did not arrive whole")
    send_head(state)
    model(yaw, state["pitch"], state["roll"])
    feel(state["shake"] if state["feel"] < 0 else state["feel"])
    print(f"{name} at {yaw:g} degrees, automatic exposure {ae_at(state) * 1000:.3g} ms at ISO 100")


def ae_at(state):
    at = ((state["yaw"] + state["turn"]) / 10 + 18) % 36
    i = int(at)
    return state["table"][i] + (at - i) * (state["table"][i + 1] - state["table"][i])


def turn(yaw, pitch=None, roll=None):
    state = load_state()
    state.update(yaw=yaw, turn=0., start=0., seconds=1.)
    if pitch is not None:
        state.update(pitch=pitch, roll=roll)
    send_head(state)
    model(yaw, state["pitch"], state["roll"])
    feel(state["shake"] if state["feel"] < 0 else state["feel"])


def sweep(first, last, seconds):
    state = load_state()
    turn(first)
    time.sleep(1)
    before = time.monotonic()
    up = float(shell("cat /proc/uptime").split()[0])
    lag = up - (before + time.monotonic()) / 2          # the emulator's clock against this computer's
    begin = time.monotonic() + 1.0
    state.update(yaw=first, turn=last - first, seconds=seconds, start=begin + lag)
    send_head(state)
    print(json.dumps({"start": state["start"], "from": first, "to": last, "seconds": seconds}), flush=True)
    while (passed := time.monotonic() - begin) < seconds:
        if passed > 0:
            model(first + (last - first) * passed / seconds, state["pitch"], state["roll"])
        time.sleep(0.015)
    model(last, state["pitch"], state["roll"])


def truth(path, ae=None):
    import cv2
    import numpy as np
    import scenes
    s = load_state()
    light = scenes.seen(scenes.strip(s["scene"]), s["yaw"] + s["turn"], s["pitch"], s["roll"])
    exposure = float(ae) / 1000 if ae else ae_at(s)
    cv2.imwrite(path, (scenes.curve(light * s["gain"] * exposure / FULL) * 255 + 0.5).astype(np.uint8))


def main(arguments):
    match arguments:
        case ["show", name, yaw, *options] if all("=" in o for o in options):
            show(name, float(yaw), dict(o.split("=", 1) for o in options))
        case ["turn", yaw]:
            check_emulator()
            turn(float(yaw))
        case ["turn", yaw, pitch, roll]:
            check_emulator()
            turn(float(yaw), float(pitch), float(roll))
        case ["sweep", first, last, seconds]:
            check_emulator()
            sweep(float(first), float(last), float(seconds))
        case ["truth", path]:
            truth(path)
        case ["truth", path, ae] if ae.startswith("ae="):
            truth(path, ae[3:])
        case ["off"]:
            off(refuse_others())
        case ["scenes"]:
            import scenes
            for name, about in scenes.SCENES.items():
                print(name, about[0], f"EV {about[2]}")
        case _:
            sys.exit(__doc__)


if __name__ == "__main__":
    main(sys.argv[1:])
