# SPDX-License-Identifier: GPL-3.0-or-later
"""angles.py FOLDER SCENE: checks each photo against the scene at its noted angles, and lays all side by side by angle
into check.jpg, without any matching. Run with python3 -I."""
import csv, sys
sys.dont_write_bytecode = True
from os.path import dirname
sys.path.insert(0, dirname(__file__))
import cv2
import numpy as np
import scenes as s
D = sys.argv[1]
strip = s.strip(sys.argv[2])
W = 3600; k = W / (2 * np.pi); H = 1500
sheet, weight = np.zeros((H, W, 3), np.float32), np.zeros((H, W, 1), np.float32)
yy, xx = np.mgrid[0:H, 0:W].astype(np.float32)
az, h = (xx / W - .5) * 2 * np.pi, (yy - H / 2) / k
errors, blown = [], []
for row in csv.DictReader(open(D + "/angles.csv")):
    yaw, pitch, roll = (float(row[n]) for n in ("yaw", "pitch", "roll"))
    p = cv2.imread(f"{D}/{row['file']}")
    t = s.seen(strip, yaw, pitch, roll)
    t = (s.curve(t * s.meter(t)) * 255).astype(np.uint8)
    o = cv2.ORB_create(3000, fastThreshold=8)
    (k1, d1), (k2, d2) = o.detectAndCompute(t, None), o.detectAndCompute(p, None)
    m = cv2.BFMatcher(cv2.NORM_HAMMING, True).match(d1, d2)
    M, good = cv2.estimateAffinePartial2D(np.float32([k1[i.queryIdx].pt for i in m]), np.float32([k2[i.trainIdx].pt for i in m]), ransacReprojThreshold=3)
    c = M @ np.array([s.SHORT / 2, s.LONG / 2, 1]) - (s.SHORT / 2, s.LONG / 2)
    errors.append((*np.degrees(c / s.FOCAL), np.degrees(np.arctan2(M[1, 0], M[0, 0])), int(good.sum())))
    a, b, r = np.radians([yaw, pitch, roll])
    x, y, z = np.sin(az - a), h, np.cos(az - a)
    y, z = y * np.cos(b) + z * np.sin(b), -y * np.sin(b) + z * np.cos(b)
    x, y = x * np.cos(r) + y * np.sin(r), -x * np.sin(r) + y * np.cos(r)
    u, v = x / z * s.FOCAL, y / z * s.FOCAL
    r2 = (u * u + v * v) / (s.SHORT ** 2 + s.LONG ** 2) * 4
    u, v = u * (1 + s.BEND * r2) + s.SHORT / 2, v * (1 + s.BEND * r2) + s.LONG / 2
    w = np.clip(np.minimum(np.minimum(u, s.SHORT - u), np.minimum(v, s.LONG - v)) / 60, 0, 1) * (z > .1)
    sheet += cv2.remap(p, u.astype(np.float32), v.astype(np.float32), cv2.INTER_AREA).astype(np.float32) * w[:, :, None]
    weight += w[:, :, None]
cv2.imwrite(D + "/check.jpg", sheet / np.maximum(weight, 1e-3))
for e in errors: print("off by %+.2f to the side, %+.2f down, turned %+.2f degrees (%d points)" % e)
