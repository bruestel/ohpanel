#!/usr/bin/env python3
"""Generate the ESP32-S3-4848S040 display design and compact asset package.

The S3 panel shares the command-driven Engine with the Nextion design. Its
renderer uses the same layout description (promoted from the EU 480x320 design
to 480x480) and the same .zi fonts, but pictures are transparent RGBA sources
packed as zlib-compressed RGB565+alpha records. Identical pictures are stored
once and referenced by every Nextion picture id that resolves to them.

Outputs (all deterministic):
  www/layout-s3-4848s040.json
  boards/s3-4848s040/display-manifest-s3-4848s040.json
  components/app_display_s3/src/s3_assets.bin  (embedded on the S3 build; not in git)

Run standalone (needs Pillow/numpy; the PlatformIO hook falls back to the
system Python when its own interpreter lacks them):
  python3 tools/gen_s3.py --all
"""

import hashlib
import json
import os
import pathlib
import shutil
import struct
import sys
import zlib

# Resolve ROOT when running via PlatformIO (where __file__ may not be defined)
if '__file__' in dir():
    ROOT = pathlib.Path(__file__).resolve().parent.parent
else:
    # When run via PlatformIO extra_scripts, __file__ is not defined;
    # use the current working directory's parent to find the project root.
    ROOT = pathlib.Path.cwd()
    # Walk up to find the project root (contains .pio or is the project dir)
    for p in pathlib.Path.cwd().parents:
        if (p / '.pio').exists() or (p / 'platformio.ini').exists():
            ROOT = p
            break
NEXTION = ROOT / "boards" / "nspanel" / "nextion"
ASSETS = NEXTION / "assets"
LOTTIE = ROOT.parent / "android" / "app" / "src" / "main" / "assets" / "design" / "weather-lottie"   # the app's
S3 = ROOT / "boards" / "s3-4848s040"
VARIANT = "s3-4848s040"
LAYOUT = ROOT / "www" / f"layout-{VARIANT}.json"
MANIFEST = S3 / f"display-manifest-{VARIANT}.json"
BIN = ROOT / "components" / "app_display_s3" / "src" / "s3_assets.bin"
FONTS = ROOT / "build" / "s3-fonts"
MAGIC = b"OHS3A3\0\0"

sys.path.insert(0, str(ROOT / "tools"))
import s3_places  # noqa: E402

CLOSE_AT = (round(s3_places.RIGHT) - s3_places.CLOSE, 6)
BOOT_LOGO = (420, 90)


def _obj_text(n, x, y, w, h, font, *, pco=65535, bco=65535, sta=0, xc=0, yc=0, txt="", pic=65535):
    return {"n": n, "t": 116, "x": x, "y": y, "w": w, "h": h, "f": font, "pco": pco, "bco": bco,
            "sta": sta, "xc": xc, "yc": yc, "txt": txt, "pic": pic}


def _supplemental_pages(layout, manifest):
    """The layout JSON built for the web preview only covers the previewed pages;
    the firmware also draws boot, blank, volpage, netpage and splash. Build
    those from ohpanel_hmi.py's layout constants, for 480x480."""
    default_bg = manifest.get("default_background", "aurora")
    bgs = {b["id"]: int(b["pic"]) for b in manifest.get("backgrounds", [])}
    bg_pic = bgs.get(default_bg, 48)
    close_pic = int(manifest.get("pictures", {}).get(default_bg, {}).get("close", {}).get("x", 45))
    restart = manifest.get("pictures", {}).get(default_bg, {}).get("restart", {"off": 51, "on": 52})
    logo = manifest.get("pictures", {}).get(default_bg, {}).get("logo", {})
    logo_pic = int(logo.get("boot", logo.get("dock", 50)))
    pages = layout["pages"]

    # boot: the logo as large as the screen allows, under it what the panel is doing and five label/value rows; the
    # hotspot's QR code at the bottom right (only the first three rows then, each value under its label: S3Arrange.cpp).
    boot_objs, boot_touch = [], []
    boot_objs.append({"n": "logo_pic", "t": 112, "x": 30, "y": 58, "w": BOOT_LOGO[0], "h": BOOT_LOGO[1], "pic": logo_pic})
    boot_objs.append(_obj_text("status", 30, 216, 420, 36, 4, xc=0, yc=2))
    fits, qr = manifest["fit"]["boot"], (250, 234, 200, 200)
    for k, row in enumerate(("firmware", "device", "ip", "ipv6", "info")):
        y = 274 + 28 * k
        boot_objs.append(_obj_text(f"{row}_text", 30, y, 96, 24, 2, pco=52857, yc=1))
        boot_objs.append(_obj_text(f"{row}_value", 130, y, 320, 24, 2, yc=1))   # (an IPv6 address too long: shortened)
        fits[f"{row}_text"][1], fits[f"{row}_value"][1] = 96, 320
        fits[f"{row}_value"][0] = 2
    fits["status"][1] = 420
    manifest["boxes"]["boot"]["qr_area"] = list(qr)
    boot_touch.append({"n": "qr_area", "x": qr[0], "y": qr[1], "w": qr[2], "h": qr[3], "c": "qr_area", "v": "release"})
    pages["boot"] = {"pic": bg_pic, "background": True, "objects": boot_objs, "touch": boot_touch}

    # blank: the black wake page, no objects.
    pages["blank"] = {"pic": 0, "background": False, "objects": [], "touch": []}

    # splash: the display's own startup picture (covered by the firmware at once).
    pages["splash"] = {"pic": 0, "background": False, "objects": [], "touch": []}

    # volpage: title, minus/value/plus, slider, mute button, close.
    vol_objs, vol_touch = [], []
    vol_objs.append(_obj_text("title", 11, 2, 309, 30, 3, pco=50712, yc=2))
    vol_objs.append(_obj_text("value", 77, 87, 326, 64, 5, pco=52857, xc=1))
    vol_objs.append(_obj_text("minus", 13, 87, 64, 64, 5, pco=52857, xc=1))
    vol_objs.append(_obj_text("plus", 403, 87, 64, 64, 5, pco=52857, xc=1))
    vol_objs.append({"n": "slider", "t": 1, "x": 13, "y": 225, "w": 454, "h": 30, "pco": 16384, "bco": 14823,
                     "sta": 1, "pic": 65535, "wid": 14, "hig": 30})
    vol_objs.append({"n": "mute", "t": 98, "x": 13, "y": 416, "w": 454, "h": 51, "f": 7, "pco": 65535,
                     "bco": 50712, "sta": 2, "xc": 1, "yc": 1, "txt": "",
                     "pic": int(restart.get("off", 51)), "r": list(s3_places.box_of("mute"))})
    vol_objs.append({"n": "close_hs", "t": 109, "x": 363, "y": 0, "w": 117, "h": 51})
    vol_objs.append({"n": "close", "t": 112, "x": CLOSE_AT[0], "y": CLOSE_AT[1], "w": s3_places.CLOSE, "h": s3_places.CLOSE, "pic": close_pic})
    for n in ("minus", "plus"):
        vol_touch.append({"n": n, "x": {"minus": 13, "plus": 403}[n], "y": 87, "w": 64, "h": 64,
                          "c": n, "v": "release"})
    vol_touch.append({"n": "mute", "x": 13, "y": 416, "w": 454, "h": 51, "c": "mute", "v": "release"})
    vol_touch.append({"n": "close_hs", "x": 363, "y": 0, "w": 117, "h": 51, "c": "close", "v": "release"})
    vol_touch.append({"n": "close", "x": CLOSE_AT[0], "y": CLOSE_AT[1], "w": s3_places.CLOSE, "h": s3_places.CLOSE, "c": "close", "v": "release"})
    pages["volpage"] = {"pic": bg_pic, "background": True, "objects": vol_objs, "touch": vol_touch}

    # netpage: title, back arrow hotspot, nine label/value rows, close.
    net_objs, net_touch = [], []
    net_objs.append(_obj_text("title", 11, 2, 309, 30, 3, pco=50712, yc=2))
    net_objs.append({"n": "back_hs", "t": 109, "x": 15, "y": 0, "w": 300, "h": 36})
    for r in range(9):
        y = round(40.5 + 44.8 * r + 9)
        net_objs.append(_obj_text(f"row{r + 1}_text", 13, y, 130, 26, 1, pco=52857, yc=1))
        net_objs.append(_obj_text(f"row{r + 1}_value", 143, y, 324, 26, 1, xc=2, yc=1))
    net_objs.append({"n": "close_hs", "t": 109, "x": 363, "y": 0, "w": 117, "h": 51})
    net_objs.append({"n": "close", "t": 112, "x": CLOSE_AT[0], "y": CLOSE_AT[1], "w": s3_places.CLOSE, "h": s3_places.CLOSE, "pic": close_pic})
    net_touch.append({"n": "back_hs", "x": 15, "y": 0, "w": 300, "h": 36, "c": "back", "v": "release"})
    net_touch.append({"n": "close_hs", "x": 363, "y": 0, "w": 117, "h": 51, "c": "close", "v": "release"})
    net_touch.append({"n": "close", "x": CLOSE_AT[0], "y": CLOSE_AT[1], "w": s3_places.CLOSE, "h": s3_places.CLOSE, "c": "close", "v": "release"})
    pages["netpage"] = {"pic": bg_pic, "background": True, "objects": net_objs, "touch": net_touch}


def _more(layout, manifest, page, kind, have, want, slot=None):
    """More of a page's rows, cards: `kind`1.. as the last one there is, its picture's slot too."""
    objects = layout["pages"][page]
    last = f"{kind}{have}_"
    for part in ("objects", "touch"):
        objects[part] += [dict(o, n=f"{kind}{k}_" + o["n"][len(last):],
                               **({"c": o["c"].replace(last[:-1], f"{kind}{k}")} if "c" in o else {}))
                          for k in range(have + 1, want + 1) for o in objects[part] if o["n"].startswith(last)]
    for known in (layout["fit"].get(page, {}), manifest["fit"].get(page, {}), manifest["boxes"].get(page, {})):
        for n in [n for n in known if n.startswith(last)]:
            known.update({f"{kind}{k}_" + n[len(last):]: list(known[n]) for k in range(have + 1, want + 1)})
    if slot:
        for slots in list(manifest["pictures"].values()) + [v for v in layout["pictures"].values() if isinstance(v, dict)]:
            if slot + "1" in slots:
                slots.update({f"{slot}{k}": slots[slot + "1"] for k in range(have + 1, want + 1)})


def _keypad_areas(layout):
    """The keypad's buttons and backspace: what they say as they are let go (ohpanel_hmi.py has them in its events)."""
    page = layout["pages"]["keypad"]
    page["touch"] += [dict(n=o["n"], x=o["x"], y=o["y"], w=o["w"], h=o["h"], c="key" if o["n"] == "back_hs" else f"button{o['n'][2]}",
                           v="release") for o in page["objects"] if o["n"] == "back_hs" or (o["n"][0] == "b" and o["n"][1:3].isdigit())]


def _more_tiles(layout, manifest):
    """The button page's tiles of the third row: as the second's, their pictures too (each the same on this display)."""
    page = layout["pages"]["buttons"]
    for kind in ("objects", "touch"):
        page[kind] += [dict(o, n=f"tile{k}_" + o["n"][6:], **({"c": o["c"].replace("tile5", f"tile{k}")} if "c" in o else {}))
                       for k in range(9, s3_places.TILES + 1) for o in page[kind] if o["n"].startswith("tile5_")]
    for fit in (layout["fit"]["buttons"], manifest["fit"]["buttons"]):
        fit.update({f"tile{k}_{part}": list(fit[f"tile1_{part}"]) for k in range(9, s3_places.TILES + 1)
                    for part in ("name", "value", "text") if f"tile1_{part}" in fit})
    boxes = manifest["boxes"]["buttons"]
    boxes.update({f"tile{k}_{part}": list(boxes[f"tile1_{part}"]) for k in range(9, s3_places.TILES + 1)
                  for part in ("center", "pic")})
    for slots in list(manifest["pictures"].values()) + [v for v in layout["pictures"].values() if isinstance(v, dict)]:
        if "button1" in slots:
            slots.update({f"button{k}": slots["button1"] for k in range(9, s3_places.TILES + 1)})


def _place(layout, manifest):
    """Every page laid out for the display's square, at each height home's relay buttons leave it (s3_places.py): the
    first in the objects, the others in their "v" (S3Renderer::lay_out), the firmware's own places in the manifest's
    "boxes"."""
    heights = s3_places.HEIGHTS
    for name, page in layout["pages"].items():
        for kind in ("objects", "touch"):   # home's buttons are drawn otherwise
            page[kind] = [o for o in page[kind] if not o["n"].startswith("relay")]
        fields = {o["n"]: (o["x"], o["y"], o["w"], o["h"]) for o in page["touch"] + page["objects"]}
        at = {h: s3_places.places(name, fields, h) for h in heights}
        for kind in ("objects", "touch"):
            for o in page[kind]:
                n = o["n"]
                o["x"], o["y"], o["w"], o["h"] = at[heights[0]][n]
                others = [at[h][n] for h in heights[1:]]
                if any(other != at[heights[0]][n] for other in others):
                    o["v"] = others
                box = s3_places.box_of(n)
                if box and kind == "objects" and "pic" in o:
                    o["r"] = list(box)
                if o.get("t") == 1 and o["h"] > o["w"]:
                    o["wid"] = o["w"]   # an upright slider's handle, as wide as it is
        for fits in (layout["fit"], manifest["fit"]):
            for n, fit in fits.get(name, {}).items():
                if n in at[heights[0]]:
                    fit[1] = min(at[h][n][2] for h in heights)
        for n, box in manifest["boxes"].get(name, {}).items():
            if n.endswith("_center"):   # a station's logo: the tile above its name (DisplayS3.cpp, too)
                x, y, w, _ = at[heights[0]][n[:-6] + "pic"]
                box[:] = [x + 8, y + 8, w - 16, 66]
            else:
                box[:] = at[heights[0]].get(n, box)
    # places the engine reckons with itself, moved with their fields (Page.slide)
    for units in (layout["units"], manifest["units"]):
        for unit in units.values():
            unit["x"] = round(unit["x"] * s3_places.S)
    moved = round(128 * s3_places.S) - 128
    for key in ("x0", "high_x"):
        manifest["weather_line"][key] += moved


def derive():
    layout = json.loads((ROOT / "www" / "layout-eu.json").read_text(encoding="utf-8"))
    manifest = json.loads((NEXTION / "display-manifest-eu.json").read_text(encoding="utf-8"))
    layout["variant"] = manifest["variant"] = VARIANT
    layout["screen"] = layout["visible"] = [480, 480]
    layout["heights"] = list(s3_places.HEIGHTS)
    manifest["screen"] = {"w": 480, "h": 480, "visible_w": 480, "visible_h": 480}
    _more_tiles(layout, manifest)
    _more(layout, manifest, "entities", "row", 7, s3_places.ROWS)
    _more(layout, manifest, "entities_rows", "row", 7, s3_places.ROWS, "rowcard")
    _more(layout, manifest, "entities_cards", "card", 8, s3_places.CARDS, "card")
    _more(layout, manifest, "covers", "row", 4, s3_places.COVER_ROWS)
    _keypad_areas(layout)
    for page in layout["pages"].values():   # white, as on the NSPanel Pro
        for o in page["objects"]:
            if o["n"] in ("title", "caption1", "caption2"):
                o["pco"] = 65535
    for o in layout["pages"]["thermostat"]["objects"]:
        if o["n"] == "now":
            o.update(f=s3_places.NOW_FONT, h=94)
        elif o["n"] == "target":
            o.update(f=3, h=30)
    sys.path.insert(1, str(NEXTION / "tools"))
    import hmi2layout
    now = _fonts()[s3_places.NOW_FONT]
    layout["fonts"].append({"name": "Ubuntu now", "height": now[7], **hmi2layout.char_metrics(now),
                            "cap": hmi2layout.zifont.cap_rows(now)})
    for o in layout["pages"]["keypad"]["objects"]:
        if o["n"] == "typed":   # the code's places in the larger icons (S3EngineSink: eight in the smaller)
            o["f"] = 8
    sys.path.insert(1, str(NEXTION))
    import ohpanel_hmi   # here: it needs numpy, PlatformIO's Python has none
    for page, colours in ohpanel_hmi.THEME_COLOURS.items():   # the renderer goes by the design's colours (theme_roles)
        for o in layout["pages"][page]["objects"]:
            if o["n"] in colours:
                o["pco"] = {"th_dim": 52857, "th_text": 65535}[colours[o["n"]]]
    _place(layout, manifest)
    # the time as wide as it can be
    home = layout["pages"]["home"]
    clock = next(o for o in home["objects"] if o["n"] == "clock")
    font = layout["fonts"][clock["f"]]
    width = sum(font["widths"][ord(c) - font["first"]] for c in "00:00") + 6
    for place in [clock] + clock.get("v", []):
        keys = ("x", "w") if isinstance(place, dict) else (0, 2)
        spare = max(0, width - place[keys[1]])
        place[keys[0]] -= spare
        place[keys[1]] += spare
    _supplemental_pages(layout, manifest)

    # A deterministic design id, printed in logs and the web UI.
    core = {"layout": layout, "pictures": manifest.get("pictures"), "backgrounds": manifest.get("backgrounds")}
    manifest["design"] = hashlib.sha256(json.dumps(core, sort_keys=True, separators=(",", ":")).encode()).hexdigest()[:8]
    return layout, manifest


def _write_if_changed(path, data):
    if isinstance(data, str):
        data = data.encode("utf-8")
    if path.exists() and path.read_bytes() == data:
        return
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_bytes(data)


def _rgb565_bytes(img):
    """RGB image -> little-endian RGB565 raw pixels."""
    import numpy as np
    from PIL import Image
    a = np.asarray(img.convert("RGB"), dtype=np.uint32)
    rgb = ((a[:, :, 0] >> 3) << 11) | ((a[:, :, 1] >> 2) << 5) | (a[:, :, 2] >> 3)
    return rgb.astype("<u2").tobytes()


def _picture_record(img):
    """RGBA image -> (w, h, flags, raw RGB565 + optional A8)."""
    import numpy as np
    from PIL import Image
    img = img.convert("RGBA")
    a = np.asarray(img, dtype=np.uint8)
    rgb = ((a[:, :, 0].astype(np.uint32) >> 3) << 11) | ((a[:, :, 1].astype(np.uint32) >> 2) << 5) | \
          (a[:, :, 2].astype(np.uint32) >> 3)
    raw = rgb.astype("<u2").tobytes()
    alpha = a[:, :, 3]
    flags = 0
    if bool((alpha < 255).any()):
        flags = 1
        raw += alpha.tobytes()
    w, h = img.size
    return w, h, flags, raw


def _backgrounds():
    sys.path.insert(0, str(ASSETS))
    sys.path.insert(0, str(NEXTION))
    import generate
    import numpy as np
    generate.W = generate.H = 480
    out = {}
    for key, (_, fn) in generate.BACKGROUNDS.items():
        img = generate.to_rgb565(np.clip(fn(), 0, 1))
        out[key] = img.convert("RGBA")
    return out


def _close_icon(size, colours):
    """The disc with the cross, as compose.close_icon, of another size."""
    from PIL import Image, ImageDraw
    k = 8
    img = Image.new("RGBA", (size * k, size * k), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    d.ellipse((0, 0, size * k - 1, size * k - 1), fill=colours[0])
    c, arm = size * k / 2, 0.16 * size * k
    for dx in (-arm, arm):
        d.line((c - dx, c - arm, c + dx, c + arm), fill=colours[1], width=round(0.075 * size * k))
    return img.resize((size, size), Image.LANCZOS)


def _pictures(layout, manifest):
    sys.path.insert(0, str(ASSETS))
    sys.path.insert(0, str(NEXTION))
    import compose
    import generate
    from PIL import Image
    import layout as design
    generate.EDITION = "S3-4848S040"
    design.WEATHER_HOME = (0, 0, s3_places.WEATHER_HOME, s3_places.WEATHER_HOME)
    design.WEATHER_PAGE = (0, 0, s3_places.WEATHER_DAY, s3_places.WEATHER_DAY)

    backgrounds = _backgrounds()
    by_id = {}
    for b in manifest["backgrounds"]:
        by_id[int(b["pic"])] = backgrounds[b["id"]]

    style_cache = {}
    for bg, slots in manifest["pictures"].items():
        style_key = "white" if bg == "white" else "dark"
        if style_key not in style_cache:
            style_cache[style_key] = compose.slots(generate.STYLES[bg])
        slot_info = style_cache[style_key]
        for slot, states in slots.items():
            source = slot if slot in slot_info else slot.rstrip("0123456789") + "1"   # more of them than the design has
            if source not in slot_info:
                raise SystemExit(f"gen_s3: no source pictures for slot {bg}/{slot}")
            x, y, w, h, pictures = slot_info[source]
            if slot == "wheel":
                w = h = s3_places.WHEEL
                pictures = {"disc": generate.colour_wheel(w)}
            elif slot == "ctemp":
                w, h = s3_places.SLIDER
                pictures = {"track": generate.colour_temperature(w, h)}
            elif slot == "close":
                w = h = s3_places.CLOSE
                pictures = {"x": _close_icon(w, generate.STYLES[bg]["close"])}
            elif slot.rstrip("0123456789") in s3_places.BOX_SLOTS:   # drawn as a box: its colour
                pictures = {state: pic.crop((w // 2, h // 2, w // 2 + 1, h // 2 + 1)) for state, pic in pictures.items()}
                w = h = 1
            if slot == "logo":
                w, h = BOOT_LOGO
            if slot in ("logo", "splash"):   # "for S3-4848S040" under the wordmark, not "for NSPanel" (logo/make.py)
                words = {"ink": (16, 16, 16), "sub": (90, 90, 90)} if generate.STYLES[bg]["light"] else {}
                pictures = {state: generate.logo(w, h, **words) for state in pictures}
            for state, pid in states.items():
                if state not in pictures:
                    raise SystemExit(f"gen_s3: no source picture for {bg}/{slot}/{state}")
                pic = pictures[state]
                if slot.startswith("weather"):
                    pic = compose.fit_icon(pic, w, h, bottom=slot == "weather_home")
                elif pic.size != (w, h):
                    raise SystemExit(f"gen_s3: {bg}/{slot}/{state}: {pic.size} != {(w, h)}")
                by_id[int(pid)] = pic.convert("RGBA")
    return backgrounds, by_id


def _fonts():
    sys.path.insert(0, str(NEXTION))
    sys.path.insert(0, str(NEXTION / "tools"))
    import fonts
    built = fonts.build(str(FONTS))
    # the thermostat's temperature 1.3 times as large, as the ring is
    path, stamp = FONTS / "now.zi", FONTS / "now.stamp"
    made_from = fonts.fingerprint() + "84"
    if not path.exists() or not stamp.exists() or stamp.read_text() != made_from:
        path.write_bytes(fonts.make(fonts.UBUNTU_NAME + " now", 94, [(fonts.UBUNTU, 84, 78, "latin1")]))
        stamp.write_text(made_from)
    return built + [path.read_bytes()]


FONT_BLOCK = 8192


def _font_blocks(raw):
    """A font in blocks packed one by one: a page needs a few glyphs of an icon font of up to 1.8 MB, and unpacks
    the blocks they are in. Before them the block size, their number and where each starts (and the last ends)."""
    blocks = [zlib.compress(raw[at:at + FONT_BLOCK], 9) for at in range(0, len(raw), FONT_BLOCK)]
    starts = [8 + 4 * (len(blocks) + 1)]
    for block in blocks:
        starts.append(starts[-1] + len(block))
    return struct.pack(f"<{len(starts) + 2}I", FONT_BLOCK, len(blocks), *starts) + b"".join(blocks)


def build_binary():
    layout, manifest = derive()
    _write_if_changed(LAYOUT, json.dumps(layout, separators=(",", ":"), ensure_ascii=False))
    _write_if_changed(MANIFEST, json.dumps(manifest, separators=(",", ":"), ensure_ascii=False))

    fonts = _fonts()
    _, by_id = _pictures(layout, manifest)

    records = []
    record_index = {}
    id_map = []
    for pid in sorted(by_id):
        w, h, flags, raw = _picture_record(by_id[pid])
        key = (w, h, flags, hashlib.sha256(raw).digest())
        idx = record_index.get(key)
        if idx is None:
            idx = len(records)
            record_index[key] = idx
            records.append((w, h, flags, raw))
        id_map.append((pid, idx))

    # the weather icons that move: Meteocons' Lottie animations, by the id of the still picture; White keeps those
    moving = {}
    for bg, slots in manifest["pictures"].items():
        for slot in ("weather_home", "weather_page") if bg != "white" else ():
            for name, pid in slots.get(slot, {}).items():
                if (LOTTIE / f"{name}.json").exists():
                    moving[int(pid)] = name
    lotties = {name: json.dumps(json.loads((LOTTIE / f"{name}.json").read_text(encoding="utf-8")),
                                separators=(",", ":")).encode() for name in sorted(set(moving.values()))}

    header_size = 32
    font_dir_size = 16 * len(fonts)
    rec_dir_size = 20 * len(records)
    map_dir_size = 8 * len(id_map)
    cursor = header_size + font_dir_size + rec_dir_size + map_dir_size + 16 * len(moving)

    font_entries, font_data = [], bytearray()
    for fid, raw in enumerate(fonts):
        comp = _font_blocks(raw)
        font_entries.append((fid, 0, len(raw), len(comp), cursor))
        font_data += comp
        cursor += len(comp)
    pic_entries, pic_data = [], bytearray()
    for w, h, flags, raw in records:
        comp = zlib.compress(raw, 9)
        pic_entries.append((w, h, flags, len(raw), len(comp), cursor))
        pic_data += comp
        cursor += len(comp)

    lottie_entries, lottie_data = {}, bytearray()
    for name, raw in lotties.items():
        comp = zlib.compress(raw, 9)
        lottie_entries[name] = (len(raw), len(comp), cursor)
        lottie_data += comp
        cursor += len(comp)

    payload_for_crc = bytearray()
    for e in font_entries:
        payload_for_crc += struct.pack("<HHIII", *e)
    for w, h, flags, rsz, csz, off in pic_entries:
        payload_for_crc += struct.pack("<HHHHIII", w, h, flags, 0, rsz, csz, off)
    for pid, idx in id_map:
        payload_for_crc += struct.pack("<II", pid, idx)
    for pid, name in sorted(moving.items()):
        payload_for_crc += struct.pack("<IIII", pid, *lottie_entries[name])
    payload_for_crc += font_data + pic_data + lottie_data

    out = bytearray(MAGIC)
    out += struct.pack("<6I", zlib.crc32(payload_for_crc), len(payload_for_crc), len(fonts), len(records),
                       len(id_map), len(moving))
    out += payload_for_crc
    _write_if_changed(BIN, bytes(out))

    return len(fonts), len(records), len(id_map), len(out)


def ensure(project_root=None):
    """Regenerate S3 assets only when inputs change."""
    root = pathlib.Path(project_root) if project_root else ROOT
    design = ROOT.parent / "shared" / "design"
    inputs = [ROOT / "www" / "layout-eu.json", NEXTION / "display-manifest-eu.json", ROOT / "tools" / "gen_s3.py",
              ROOT / "tools" / "s3_places.py", *NEXTION.glob("*.py"), *(NEXTION / "tools").glob("*.py"),
              *ASSETS.glob("*.py"), *(ASSETS / "eu").rglob("*"), *LOTTIE.glob("*.json"),
              *(p for p in design.rglob("*") if "__pycache__" not in p.parts)]
    h = hashlib.sha256()
    for p in sorted(p for p in inputs if p.is_file()):
        h.update(str(p.relative_to(ROOT.parent)).encode())
        h.update(p.read_bytes())
    stamp = root / ".pio" / "s3-assets-cache" / "fingerprint"
    expected = h.hexdigest()
    outputs = [LAYOUT, MANIFEST, BIN]
    if stamp.exists() and all(p.exists() for p in outputs) and stamp.read_text(encoding="utf-8") == expected:
        return
    # The PlatformIO Python may not have Pillow/numpy: locate one that does.
    candidates = [sys.executable, shutil.which("python3"), shutil.which("python")]
    chosen = None
    import subprocess
    for exe in [c for c in candidates if c]:
        try:
            r = subprocess.run([exe, "-c", "import PIL, numpy"], capture_output=True)
            if r.returncode == 0:
                chosen = exe
                break
        except OSError:
            pass
    if chosen is None:
        raise SystemExit("gen_s3: need a Python interpreter with Pillow and numpy")
    subprocess.run([chosen, str(ROOT / "tools" / "gen_s3.py"), "--all"], check=True)
    stamp.parent.mkdir(parents=True, exist_ok=True)
    stamp.write_text(expected, encoding="utf-8")


if __name__ == "__main__":
    if "--all" in sys.argv or len(sys.argv) == 1:
        nf, nr, nid, size = build_binary()
        print(
            f"gen_s3: {nf} fonts, {nr} unique pictures "
            f"for {nid} picture ids, {size} bytes"
        )
    else:
        sys.exit(__doc__)

elif "__file__" not in globals():
    # Loaded by PlatformIO as an extra_script.
    print("gen_s3: PlatformIO hook invoked")
    ensure()
