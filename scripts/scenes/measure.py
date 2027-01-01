# SPDX-License-Identifier: GPL-3.0-or-later
"""measure.py PREFIX: compares PREFIX-{hand,still}-*.jpg with PREFIX-truth.png, and with -truth3.png, 3 stops darker."""
import glob, sys
sys.dont_write_bytecode = True
import cv2
import numpy as np
from os.path import basename, dirname
sys.path.insert(0, dirname(__file__))
from scenes import linear


def match(a, b):
    o = cv2.ORB_create(5000, fastThreshold=8)
    (k1, d1), (k2, d2) = o.detectAndCompute(a, None), o.detectAndCompute(b, None)
    m = cv2.BFMatcher(cv2.NORM_HAMMING, True).match(d1, d2)
    M, good = cv2.estimateAffinePartial2D(np.float32([k1[i.queryIdx].pt for i in m]),
                                          np.float32([k2[i.trainIdx].pt for i in m]), ransacReprojThreshold=2)
    return M, int(good.sum())


p = sys.argv[1]
truth, short = cv2.imread(p + "-truth.png"), cv2.imread(p + "-truth3.png")
band = lambda x, s: cv2.GaussianBlur(x, (0, 0), s) - cv2.GaussianBlur(x, (0, 0), 2 * s)
print("photo                  blown% | dark areas: stops off, noise, red and blue off in stops | middle: stops off | "
      "detail kept fine/coarse | detail in blown area")
for f in sorted(glob.glob(p + "-hand-*.jpg") + glob.glob(p + "-still-*.jpg")):
    photo = cv2.imread(f)                        # turned upright by its orientation mark
    M, good = match(cv2.cvtColor(truth, 6), cv2.cvtColor(photo, 6))
    size = (photo.shape[1], photo.shape[0])
    t, s = (cv2.warpAffine(x, M, size, flags=cv2.INTER_CUBIC)[60:-60, 60:-60] for x in (truth, short))
    a = photo[60:-60, 60:-60]
    grey = lambda x: cv2.cvtColor(x, 6).astype(np.float32)
    tg, ag = grey(t), grey(a)
    smooth = lambda x: cv2.GaussianBlur(linear(x.astype(np.float32) / 255), (0, 0), 6)
    tl, al = smooth(t), smooth(a)
    tone = cv2.GaussianBlur(tg, (0, 0), 6)
    blown, dark, middle = t.max(2) >= 252, (tone > 12) & (tone < 60), (tone > 80) & (tone < 160)
    stops = lambda k, c: float(np.median(np.log2((al[k][:, c] + 1e-4) / (tl[k][:, c] + 1e-4))))
    # Noise: what is left at the finest scale after the matching part of the truth has gone.
    hf, ht = ag - cv2.GaussianBlur(ag, (0, 0), 1.2), tg - cv2.GaussianBlur(tg, (0, 0), 1.2)
    flat = dark & (cv2.GaussianBlur(np.abs(ht), (0, 0), 4) < 1.0)
    noise = float(np.median(np.abs(hf[flat]))) * 1.48 if flat.sum() > 2000 else float("nan")
    inside = ~cv2.dilate(blown.astype(np.uint8), np.ones((9, 9))).astype(bool) & (tg > 30)
    kept = [float((band(tg, w)[inside] * band(ag, w)[inside]).sum() / (band(tg, w)[inside] ** 2).sum()) for w in (.7, 2.8)]
    core = cv2.erode(blown.astype(np.uint8), np.ones((9, 9))).astype(bool)
    seen = float(np.corrcoef(band(grey(s), 2)[core], band(ag, 2)[core])[0, 1]) if core.sum() > 5000 else float("nan")
    g = stops(dark, 1)
    print(f"{basename(f)[:-4]:28s} {(a.max(2) >= 252).mean() * 100:5.1f} | {g:+.2f} {noise:.1f} {stops(dark, 2) - g:+.2f} "
          f"{stops(dark, 0) - g:+.2f} | {stops(middle, 1):+.2f} | {kept[0]:.2f} {kept[1]:.2f} | {seen:.2f}  ({good} points)")
print(f"{'truth':28s} {(truth.max(2) >= 252).mean() * 100:5.1f}")
