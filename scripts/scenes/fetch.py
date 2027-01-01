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


wrong = False
for name, size, kind in want:
    info = f"{d}/info/{name}.json"
    if not os.path.exists(info):
        download(f"https://api.polyhaven.com/files/{name}", info)
    with open(info) as file:
        files = json.load(file)
    entry = files["tonemapped"] if size == "jpg" else files["hdri"][size][kind]
    out = f"{d}/{entry['url'].rsplit('/', 1)[1]}"
    if not os.path.exists(out):
        download(entry["url"], out)
    with open(out, "rb") as file:
        ok = hashlib.file_digest(file, "md5").hexdigest() == entry["md5"]
    wrong |= not ok
    print(os.path.basename(out), os.path.getsize(out), "md5 ok" if ok else "MD5 WRONG", entry["url"], flush=True)
sys.exit(1 if wrong else 0)
