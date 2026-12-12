"""Draws the iOS app icon from brand/icon.svg's shapes: the teal P and signal dot, full bleed on #0E1114
(iOS adds its own corner mask). Needs Pillow."""
import json
import math
import os

from PIL import Image, ImageDraw

S, K = 1024, 4                     # output size, supersampling
BG, TEAL = (14, 17, 20), (20, 184, 166)
OUT = os.path.join(os.path.dirname(__file__), "Pingset", "Assets.xcassets", "AppIcon.appiconset")
UNIT = S * K / 64 * 1.02            # svg units → pixels


def p(x, y):
    # The P + dot spans x 21–51, y 18–50 on the 64-unit grid: centre it.
    return (S * K / 2 + (x - 36) * UNIT, S * K / 2 + (y - 34) * UNIT)


def arc(cx, cy, rx, ry, a0, a1, n=64):
    return [p(cx + rx * math.cos(math.radians(a0 + (a1 - a0) * i / n)), cy + ry * math.sin(math.radians(a0 + (a1 - a0) * i / n))) for i in range(n + 1)]


img = Image.new("RGB", (S * K, S * K), BG)
d = ImageDraw.Draw(img)
outer = [p(21, 48), p(21, 18), p(34.5, 18)] + arc(34.5, 30, 12.5, 12, -90, 90) + [p(28, 42), p(28, 48)]
d.polygon(outer, fill=TEAL)
hole = [p(28, 25), p(34.2, 25)] + arc(34.2, 30, 5.8, 5, -90, 90) + [p(28, 35)]
d.polygon(hole, fill=BG)
cx, cy = p(46.5, 45.5)
r = 4.5 * UNIT
d.ellipse([cx - r, cy - r, cx + r, cy + r], fill=TEAL)
img = img.resize((S, S), Image.LANCZOS)
os.makedirs(OUT, exist_ok=True)
img.save(os.path.join(OUT, "icon-1024.png"))
json.dump({"images": [{"filename": "icon-1024.png", "idiom": "universal", "platform": "ios", "size": "1024x1024"}],
           "info": {"author": "xcode", "version": 1}}, open(os.path.join(OUT, "Contents.json"), "w"), indent=2)
print("wrote", OUT)
