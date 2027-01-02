#!/usr/bin/env python3
"""
The icon set, made for both panel families: the ESP32's firmware embeds it (esp32/tools/gen_display_assets.py), the
NSPanel Pro's app has it for its Panel page (android/app/build.gradle.kts).

- the icon table (icons.json: Material Design Icons name -> UTF-8 glyph of the display's icon font, and OHpanel's own
  icons, own_icons.py), which the ESP32's firmware inflates into PSRAM;
- for the web interface (preview, icon chooser), so it needs no icon font from the internet: a 24 px picture of every
  glyph, 2 bits per pixel, and the categories and aliases of the icons (icon-meta.json).

The icon set, little endian:

    0   magic "OHASSET3"
    8   u32 version: CRC-32 of everything after the header
    12  u32 length of everything after the header
    16  u32 number of icons
    20  u32 size of the table as the firmware keeps it: "name\\0" + 3 glyph bytes per icon
    24  u32 table size, compressed
    28  u32 picture size in pixels (24)
    32  the table, zlib (all the firmware reads; a third smaller than the names with their glyphs would be):
        the names, sorted, each a byte with how many letters it shares with the one before (less than 45, and no
        letter is: it begins the next name) and the letters that follow,
        then of every icon the upper byte of its glyph's code point, then of every icon the lower one;
        then for the web interface:
        u32 number of glyphs, u32 pictures inflated, u32 pictures compressed,
        u32 meta inflated, u32 meta compressed
        the pictures, LZMA ("alone" format): per glyph (U+E000 + n) size*size
        pixels, row by row, 2 bits each (0 transparent .. 3 opaque), the first
        pixel in the top bits of a byte
        the meta, LZMA: JSON {"version", "categories": [name], "of": [per
        glyph its category numbers], "aliases": [per glyph its aliases]}

LZMA, not zlib, for these: the pictures take a third less, which is what lets
the newest icons, their categories and aliases fit the firmware's slot. The browser
has no LZMA, the web interface brings a decoder.

The pictures are drawn from the Material Design Icons font
(shared/design/fonts) by the code point the display's font has for the icon
(U+E000 + n there is U+F0001 + n in the font), so the web interface shows what
the panel shows, also for icons the font has renamed since.

    python3 shared/design/icon_set.py [--raw table.bin] [--packed table.bin] [--image icon_set.bin]
"""

import hashlib
import json
import pathlib
import struct
import sys
import zlib

SCRIPT = pathlib.Path(__file__).resolve()
DESIGN = SCRIPT.parent
sys.path.insert(0, str(DESIGN))
import own_icons  # noqa: E402

ICONS = DESIGN / "icons.json"
META = DESIGN / "icon-meta.json"
FONT = DESIGN / "fonts" / "materialdesignicons-webfont.ttf"
CACHE = DESIGN.parent.parent / "build" / "assets-cache"
MAGIC = b"OHASSET3"
HEADER = 32
SIZE = 24


def icons():
    """(name, glyph bytes) sorted by name: the MDI table and OHpanel's own icons."""
    out = []
    table = json.loads(ICONS.read_text())
    for name, code in own_icons.code_points().items():
        if name in table:
            raise SystemExit(f"icon_set: own icon {name} is in the MDI table too")
        table[name] = chr(code).encode().hex()
    for name, glyph in sorted(table.items()):
        glyph = bytes.fromhex(glyph)
        if len(glyph) != 3:
            raise SystemExit(f"icon_set: {name}: glyph is not 3 bytes")
        out.append((name, glyph))
    return out


def raw_table():
    return b"".join(name.encode("ascii") + b"\0" + glyph for name, glyph in icons())


def packed_table():
    names, before = bytearray(), ""
    for name, _ in icons():
        shared = next((k for k, (a, b) in enumerate(zip(name, before)) if a != b), min(len(name), len(before)))
        if shared >= ord("-") or min(name) < "-":
            raise SystemExit(f"icon_set: {name}: its letters or what it shares do not fit the table")
        names += bytes([shared]) + name[shared:].encode("ascii")
        before = name
    codes = [ord(glyph.decode("utf-8")) for _, glyph in icons()]
    return bytes(names) + bytes(c >> 8 for c in codes) + bytes(c & 255 for c in codes)


def glyph_count():
    """Pictures for the glyphs U+E000 .. U+E000 + n - 1: up to the highest the table uses."""
    return max(ord(g.decode("utf-8")) for _, g in icons() if g != "\uffff".encode()) - 0xE000 + 1


def pictures():
    """The 2-bit pictures of all glyphs."""
    import numpy as np
    from PIL import Image, ImageDraw, ImageFont

    font = ImageFont.truetype(str(FONT), SIZE)
    ascent, descent = font.getmetrics()
    baseline = round(SIZE * ascent / (ascent + descent))  # the em square fills the picture
    mine = {code - 0xE000: own_icons.icons()[name][0] for name, code in own_icons.code_points().items()}
    out = bytearray()
    for n in range(glyph_count()):
        if n in mine:
            img = mine[n](SIZE)
            if img.width != SIZE:   # a line badge's piece, narrower: in the middle of the square
                square = Image.new("L", (SIZE, SIZE), 0)
                square.paste(img, ((SIZE - img.width) // 2, 0))
                img = square
        else:
            img = Image.new("L", (SIZE, SIZE), 0)
            ImageDraw.Draw(img).text((0, baseline), chr(0xF0001 + n), font=font, fill=255, anchor="ls")
        levels = (np.asarray(img, dtype=np.uint16) * 3 + 127) // 255
        flat = levels.reshape(-1, 4)
        out += (flat[:, 0] << 6 | flat[:, 1] << 4 | flat[:, 2] << 2 | flat[:, 3]).astype(np.uint8).tobytes()
    return bytes(out)


def meta():
    """Categories and aliases per glyph, as JSON."""
    src = json.loads(META.read_text())
    n = glyph_count()
    of, aliases = [[] for _ in range(n)], [[] for _ in range(n)]
    table = dict(icons())
    for name, info in src["icons"].items():
        k = ord(table[name].decode("utf-8")) - 0xE000
        of[k], aliases[k] = info["c"], info["a"]
    categories = src["categories"] + [own_icons.CATEGORY]
    for name, (_, words) in own_icons.icons().items():
        k = ord(table[name].decode("utf-8")) - 0xE000
        # a line badge's pieces are no icons to choose: in no category (the chooser leaves them out)
        of[k], aliases[k] = ([] if name.startswith(own_icons.BADGE) else [len(categories) - 1]), words
    return json.dumps({"version": src["version"], "categories": categories, "of": of, "aliases": aliases},
                      separators=(",", ":"), ensure_ascii=False).encode()


def lzma_alone(data):
    import lzma
    return lzma.compress(data, format=lzma.FORMAT_ALONE,
                         filters=[{"id": lzma.FILTER_LZMA1, "preset": 9 | lzma.PRESET_EXTREME}])


def image():
    """The icon set; cached in the build directory by its inputs."""
    key = hashlib.sha256()
    for path in [ICONS, META, FONT, SCRIPT] + [pathlib.Path(p) for p in own_icons.files()]:
        key.update(path.read_bytes())
    cache = CACHE / (key.hexdigest()[:16] + ".bin")
    if cache.is_file():
        return cache.read_bytes()
    try:
        import numpy  # noqa: F401
        import PIL  # noqa: F401
    except ImportError:
        # PlatformIO's Python may lack them: drawing goes to the system's
        import subprocess
        cache.parent.mkdir(parents=True, exist_ok=True)
        subprocess.run(["python3", str(SCRIPT), "--image", str(cache)], check=True)
        return cache.read_bytes()
    table, table_z = raw_table(), zlib.compress(packed_table(), 9)
    pics, info = pictures(), meta()
    pics_z, info_z = lzma_alone(pics), lzma_alone(info)
    payload = table_z + struct.pack("<5I", glyph_count(), len(pics), len(pics_z), len(info), len(info_z)) \
        + pics_z + info_z
    blob = MAGIC + struct.pack("<6I", zlib.crc32(payload), len(payload), len(icons()), len(table), len(table_z),
                               SIZE) + payload
    assert len(blob) - len(payload) == HEADER
    cache.parent.mkdir(parents=True, exist_ok=True)
    cache.write_bytes(blob)
    return blob


def smaller(blob, deflate):
    """The same set, its table compressed by `deflate`: the ESP32's build has a better one than zlib."""
    head = list(struct.unpack_from("<6I", blob, 8))
    table = deflate(zlib.decompress(blob[HEADER:HEADER + head[4]]))
    payload = table + blob[HEADER + head[4]:]
    head[0], head[1], head[4] = zlib.crc32(payload), len(payload), len(table)
    return MAGIC + struct.pack("<6I", *head) + payload


def main():
    args = sys.argv[1:]
    if not args or len(args) % 2:
        sys.exit(__doc__)
    for flag, path in zip(args[::2], args[1::2]):
        if flag == "--raw":
            pathlib.Path(path).write_bytes(raw_table())
        elif flag == "--packed":
            pathlib.Path(path).write_bytes(packed_table())
        elif flag == "--image":
            pathlib.Path(path).write_bytes(image())
        else:
            sys.exit(__doc__)


if __name__ == "__main__":
    main()
