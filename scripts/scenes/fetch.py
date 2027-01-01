# SPDX-License-Identifier: GPL-3.0-or-later
"""Downloads the CC0 pictures of the scenes from Poly Haven into $SCENES/downloads and checks each by its MD5.
SCENES is ~/android-build/real-scenes if it is not set. Run with python3 -I."""
import hashlib
import json
import os
import subprocess
import sys

d = os.path.join(os.environ.get("SCENES") or os.path.expanduser("~/android-build/real-scenes"), "downloads")
want = [("hotel_room", "8k", "exr"), ("cobblestone_street_night", "8k", "hdr"), ("wide_street_01", "4k", "exr"),
        ("wide_street_01", "jpg", ""), ("urban_alley_01", "4k", "exr"), ("urban_alley_01", "jpg", ""),
        ("fireplace", "4k", "exr")]
os.makedirs(f"{d}/info", exist_ok=True)


def download(url, out):
    subprocess.run(["curl", "-sf", "-A", "Mozilla/5.0", url, "-o", out], check=True)


def fits(path, md5):
    if not os.path.exists(path):
        return False
    with open(path, "rb") as file:
        return hashlib.file_digest(file, "md5").hexdigest() == md5


wrong = False
for name, size, kind in want:
    info = f"{d}/info/{name}.json"
    if not os.path.exists(info):
        download(f"https://api.polyhaven.com/files/{name}", info + ".part")
        with open(info + ".part") as file:
            json.load(file)                     # only a whole answer gets the name
        os.replace(info + ".part", info)
    with open(info) as file:
        files = json.load(file)
    entry = files["tonemapped"] if size == "jpg" else files["hdri"][size][kind]
    out = f"{d}/{entry['url'].rsplit('/', 1)[1]}"
    ok = fits(out, entry["md5"])
    if not ok:
        # Under another name until it has proved whole, so that a broken download never counts as the picture.
        download(entry["url"], out + ".part")
        ok = fits(out + ".part", entry["md5"])
        os.replace(out + ".part", out) if ok else os.remove(out + ".part")
    wrong |= not ok
    print(os.path.basename(out), os.path.getsize(out) if os.path.exists(out) else "-", "md5 ok" if ok else "MD5 WRONG", entry["url"], flush=True)
sys.exit(1 if wrong else 0)
