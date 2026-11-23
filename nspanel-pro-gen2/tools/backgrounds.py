#!/usr/bin/env python3
"""The display design's backgrounds for the NSPanel Pro's own screen, drawn by the ESP32 design's generator
(boards/nspanel/nextion/assets/generate.py: Aurora, Dunes, Forest, Black, White) at the Pro's size -- in full colour
(the Nextion's are reduced to RGB565): an ordered dither of a quarter of an 8-bit step keeps the dark gradients
free of bands.

    nspanel-pro-gen2/tools/backgrounds.py [WxH ...]     default 480x480 (the NSPanel Pro Gen2)

Writes nspanel-pro-gen2/android/app/src/main/assets/design/backgrounds/<id>-<W>x<H>.png.
"""

import os
import sys
import types

import numpy as np
from PIL import Image

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(os.path.dirname(HERE))
GEN = os.path.join(ROOT, "boards", "nspanel", "nextion", "assets")
OUT = os.path.join(ROOT, "nspanel-pro-gen2", "android", "app", "src", "main", "assets", "design", "backgrounds")

# generate.py reads the panel variant's layout at import: a stand-in with the size (set again per size below)
sys.modules["layout"] = types.SimpleNamespace(SCREEN_W=480, SCREEN_H=480, ASSETS=OUT)
sys.path.insert(0, GEN)
import generate  # noqa: E402


def to_rgb888(img):
    h, w, _ = img.shape
    threshold = np.tile(generate.BAYER8, (h // 8 + 1, w // 8 + 1))[:h, :w, None] * 0.5
    return Image.fromarray(np.clip(np.round(img * 255 + threshold), 0, 255).astype(np.uint8), "RGB")


def main():
    sizes = sys.argv[1:] or ["480x480"]
    os.makedirs(OUT, exist_ok=True)
    for size in sizes:
        w, h = (int(v) for v in size.split("x"))
        generate.W, generate.H = w, h
        for key, (title, fn) in generate.BACKGROUNDS.items():
            path = os.path.join(OUT, f"{key}-{w}x{h}.png")
            to_rgb888(np.clip(fn(), 0, 1)).save(path, optimize=True)
            print(f"{path}: {title}")


if __name__ == "__main__":
    main()
