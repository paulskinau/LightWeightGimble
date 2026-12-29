#!/usr/bin/env python3
"""What a 360 viewer shows: a flat window looking at (yaw, pitch) in an equirectangular photo.

    python -I view.py photo.jpg out.png yaw pitch width-of-view    (degrees; yaw 180 is behind)
"""
import math
import site
import sys

sys.path.append(site.getusersitepackages())  # -I leaves out packages installed for the user
from PIL import Image

path, out = sys.argv[1], sys.argv[2]
yaw, pitch, hfov = (math.radians(float(a)) for a in sys.argv[3:6])
photo = Image.open(path).convert('RGB')
W, H = photo.size
source = photo.load()
w, h = 1200, 640
view = Image.new('RGB', (w, h))
pixels = view.load()
focal = w / 2 / math.tan(hfov / 2)
for y in range(h):
    for x in range(w):
        right, up = (x - w / 2) / focal, (h / 2 - y) / focal
        rise = math.sin(pitch) + up * math.cos(pitch)
        ahead = math.cos(pitch) - up * math.sin(pitch)
        lon = math.atan2(right, ahead) + yaw
        lat = math.atan2(rise, math.hypot(right, ahead))
        pixels[x, y] = source[int((lon / (2 * math.pi) + .5) * W) % W,
                              min(H - 1, max(0, int((.5 - lat / math.pi) * H)))]
view.save(out)
