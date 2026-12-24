#!/usr/bin/env python3
"""pixdiff.py <screenshots dir>: compare the 12 VANTAGE_AB shots (3 poses x A1 A2 B A3). Exit 1 if A/B beats noise."""
import glob, os, sys
from PIL import Image, ImageChops

def diff(a, b):
    r, g, bl = ImageChops.difference(a, b).split()
    m = ImageChops.lighter(ImageChops.lighter(r, g), bl)
    return sum(m.histogram()[1:]), m.getextrema()[1]

files = sorted(glob.glob(os.path.join(sys.argv[1], "*.png")))
if len(files) != 12:
    sys.exit(f"need 12 screenshots, found {len(files)}")
bad = False
for p in range(3):
    a1, a2, b, a3 = (Image.open(f).convert("RGB") for f in files[p * 4:p * 4 + 4])
    noise, ab, ba = diff(a1, a2), diff(a2, b), diff(b, a3)
    # shortcut: fixed margin (2x noise + 20 px); tune if real runs are noisier
    fail = ab[0] > 2 * noise[0] + 20
    bad |= fail
    print(f"pose{p + 1}: " + "  ".join(f"{n} {c} px max {m}" for n, (c, m) in
          (("A1-A2", noise), ("A2-B", ab), ("B-A3", ba))) + ("  FAIL" if fail else "  ok"))
sys.exit(int(bad))
