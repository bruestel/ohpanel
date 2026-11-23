#!/usr/bin/env python3
"""OHpanel's own icons (boards/nspanel/nextion/own_icons.py: the equalizers, the appliances, the speaker's waves, the
openHAB logo, the keypad's places ...) for the NSPanel Pro's own screen: each drawn by the ESP32 design's own code at
CELL px, white with its alpha, side by side in one picture -- the panel tints and scales them as it does an icon of
the Material Design font, in the same em square. The line badges' pieces are left out (the panel draws its badges).

    nspanel-pro-gen2/tools/own_icons.py

Writes nspanel-pro-gen2/android/app/src/main/assets/design/own-icons.png and own-icons.json ({"cell", "columns",
"icons": {name: index}}).
"""

import json
import os
import sys

from PIL import Image

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(os.path.dirname(HERE))
sys.path.insert(0, os.path.join(ROOT, "boards", "nspanel", "nextion"))
import own_icons  # noqa: E402

OUT = os.path.join(ROOT, "nspanel-pro-gen2", "android", "app", "src", "main", "assets", "design")
CELL = 96
COLUMNS = 16


def main():
    table = {n: d for n, (d, _) in own_icons.icons().items() if not n.startswith(own_icons.BADGE)}
    names = sorted(table)
    rows = (len(names) + COLUMNS - 1) // COLUMNS
    sheet = Image.new("RGBA", (COLUMNS * CELL, rows * CELL), (255, 255, 255, 0))
    for i, name in enumerate(names):
        try:
            alpha = table[name](CELL).convert("L")
        except KeyError:   # drawn on the pixel grid of the display's sizes only (the retro equalizer): its largest, sharp
            alpha = table[name](40).convert("L").resize((CELL, CELL), Image.NEAREST)
        if alpha.size != (CELL, CELL):
            alpha = alpha.resize((CELL, CELL), Image.LANCZOS)
        cell = Image.new("RGBA", (CELL, CELL), (255, 255, 255, 0))
        cell.putalpha(alpha)
        sheet.paste(cell, ((i % COLUMNS) * CELL, (i // COLUMNS) * CELL))
    os.makedirs(OUT, exist_ok=True)
    sheet.save(os.path.join(OUT, "own-icons.png"), optimize=True)
    with open(os.path.join(OUT, "own-icons.json"), "w") as f:
        json.dump({"cell": CELL, "columns": COLUMNS, "icons": {n: i for i, n in enumerate(names)}}, f, indent=0)
    print(f"{len(names)} icons, {sheet.size[0]}x{sheet.size[1]}")


if __name__ == "__main__":
    main()
