"""Where everything is on the ESP32-S3-4848S040's pages (gen_s3.py): the NSPanel EU's design laid out as the NSPanel
Pro's app does on its square screen (android screen/*.kt), with the fonts of the design at their own size.

Across, all is the design's 450 px drawn on 480. Down, each block is where the app puts it, which depends on the room
home's relay buttons leave: HEIGHTS, the page's height above them (Engine::ScreenButtons::room) -- none, label, low,
high.
"""

HEIGHTS = (480, 425, 390, 365)
W = 480
S = W / 450
MARGIN = 12 * S
RIGHT = W - MARGIN
TILE_INSET = 2           # a tile's picture is so much larger than the tile, all round
COLUMNS = 4
TILE_GAP = 14 * S
TILE = round((W - 2 * MARGIN - 3 * TILE_GAP) / COLUMNS)   # 102
TILES = 12               # three rows where the page is high enough, else the first two
ROWS, CARDS, COVER_ROWS = 10, 10, 5   # as many as show at the full height (Engine::rows_fit)
NOW_FONT = 15            # the thermostat's temperature, larger than the design's fonts (gen_s3.py)

# What is drawn as a rounded box in the colour of its picture, so of any size: its corners, and how far in it is
SIDE = round(82 * S)
BOXES = {
    "tile_pic": (round(18 * S), TILE_INSET), "side_pic": (round(18 * S), TILE_INSET), "power_pic": (round(18 * S), TILE_INSET),
    "art_pic": (round(18 * S), 0), "volume_pic": (240, 0), "fav_pic": (240, 0), "card_pic": (round(12 * S), 0),
    "chip_pic": (round(10 * S), 0), "row_pic": (round(10 * S), 0), "restart": (round(12 * S), 0), "mute": (round(12 * S), 0),
}
# the slots of those pictures: their colour alone is kept
BOX_SLOTS = ("button", "side", "power", "art", "vol", "fav", "card", "wchip", "rowcard", "restart")
WHEEL, SLIDER = 254, (round(110 * S), round(280 * S))
WEATHER_HOME, WEATHER_DAY, CLOSE = round(116 * S), round(100 * S), round(30 * S)


def box_of(name):
    """The corners and the inset of a picture drawn as a box, else None."""
    return BOXES.get("".join(c for c in name if not c.isdigit()))


class Page:
    """The places of one page's objects at one height: `at[name]` = [x, y, w, h], begun as the design has them."""

    def __init__(self, source, height):
        self.eu = source
        self.h = height
        self.at = {}
        for n, (x, y, w, h) in source.items():   # across to scale; down their middle to scale, as high as they are
            left, right = round(x * S), round((x + w) * S)
            self.at[n] = [left, round((y + h / 2) * S - h / 2), right - left, h]

    def has(self, n):
        return n in self.eu

    def put(self, n, x, y, w=None, h=None):
        if self.has(n):
            _, _, ow, oh = self.at[n]
            self.at[n] = [round(x), round(y), round(ow if w is None else w), round(oh if h is None else h)]

    def mid(self, n, cy, x=None, w=None):
        """A text's middle on cy."""
        if self.has(n):
            a = self.at[n]
            self.put(n, a[0] if x is None else x, cy - a[3] / 2, w)

    def icon(self, n, cx, cy, lift=None):
        """An icon's field, its size the design's, the icon's middle there: the fonts draw theirs low in the cell, by
        `lift`, that of 24 px by three, that of 32 by one."""
        if self.has(n):
            _, _, w, h = self.eu[n]
            self.put(n, cx - w / 2, cy - h / 2 - ({24: 3, 32: 1}.get(h, 0) if lift is None else lift), w, h)

    def line(self, n, y):
        """A text whose field ends (it stands on its bottom) where the design's bottom goes to y(bottom)."""
        if self.has(n):
            _, ey, _, eh = self.eu[n]
            self.at[n][1] = round(y(ey + eh) - eh)

    def slide(self, names, x, y):
        """Fields placed by a text's width in pixels (units, the high beside the low): moved together, not spread."""
        for n in names:
            if self.has(n):
                ex, ey, ew, eh = self.eu[n]
                self.at[n] = [ex + round(x * S) - x, round(y(ey + eh) - eh), ew, eh]


def common(p):
    if p.has("title"):
        p.put("title", MARGIN, p.at["title"][1] - 1)
    p.put("close", RIGHT - CLOSE, 6 * S, CLOSE, CLOSE)
    p.put("close_hs", W - 110 * S, 0, 110 * S, 48 * S)
    p.mid("dots", p.h - 17 * S)
    for k in (1, 2, 3):
        p.icon(f"busy{k}", W / 2 + (k - 2) * 24, p.h / 2)


def home_room(h):
    """The room home has more than the design needs, and how far the weather goes down."""
    room = 480 - h
    if not room:
        extra = (480 - 280 * S) * 0.8
        return extra, min(extra / 4, 10 * S)
    extra = 480 - (320 if h == HEIGHTS[1] else 280) * S - (0 if h == HEIGHTS[1] else room)
    return extra, min(extra / 3, 16 * S)


def home(p):
    extra, top = home_room(p.h)
    values = min(extra, 14 * S) + top
    for n in p.eu:
        if n.startswith("top") or n == "wifi":
            x, _, w, h = p.eu[n]
            p.icon(n, (x + w / 2) * S, 17.5 * S)
    for n, base in (("clock", 99), ("date", 128), ("ampm", 47)):
        if p.has(n):
            _, y, _, h = p.eu[n]
            p.at[n][1] = round(base * S) - (base - y)
    for n in ("weather_pic", "weather_hs"):
        p.put(n, 12 * S, 36 * S + top, WEATHER_HOME, WEATHER_HOME)
    if p.has("clock_hs"):
        p.put("clock_hs", RIGHT - 165 * S, 39 * S, 165 * S, 95 * S)
    # the temperature on its line at 121, today's low and high on the picture's foot at 150
    p.slide([n for n in p.eu if n.startswith("outdoor")], 142, lambda v: round(121 * S + top) + v - 121)
    p.slide([n for n in p.eu if n.startswith(("low", "high"))], 138, lambda v: round(150 * S + top) + v - 150)
    for r, cy in ((1, 174), (2, 203)):
        p.icon(f"row{r}_icon", 23.5 * S, cy * S + values)
        p.slide([n for n in p.eu if n.startswith(f"row{r}") and not n.endswith("icon")], 40,
                lambda v, cy=cy: round(cy * S + values) + v - cy)
    for r, cy in ((1, 240.5), (2, 264.5)):
        for n in [n for n in p.eu if n.startswith(f"info{r}_")]:
            y, h = p.eu[n][1], p.eu[n][3]
            p.at[n][1] = round(cy * S + extra + y - cy)
            if n.split("_")[1].startswith(("tag", "badge")):   # as wide as the badge's picture
                p.at[n][0], p.at[n][2] = round(25 * S) - 13, 26
    for i in range(12):
        cx, cy = RIGHT - (13.5 + (3 - i % 4) * 43) * S, (262.5 - 44 * (2 - i // 4)) * S + extra
        p.icon(f"short{i + 1}_icon", cx, cy)
        p.put(f"short{i + 1}_hs", cx - 21.5 * S, cy - 22 * S, 43 * S, 44 * S)


def home_clock(p):
    extra, _ = home_room(p.h)
    for n in p.eu:
        if n.startswith("top") or n == "wifi":
            x, _, w, h = p.eu[n]
            p.icon(n, (x + w / 2) * S, 17.5 * S)
    p.put("clock", 12 * S, 138 * S - 106, W - 24 * S)
    p.put("clock_hs", 12 * S, 32 * S, W - 24 * S, 110 * S)
    for n in ("date", "outdoor"):
        p.mid(n, 165 * S)
    p.put("date_hs", *p.at["date"])
    p.icon("weather_icon", (241 + 17.5) * S, 164.5 * S)
    p.put("weather_hs", 241 * S, 147 * S, 136 * S, 35 * S)
    for i in range(13):   # half a step apart: an even number of them in the middle too
        cx, cy = W / 2 + (i - 6) * 28 * S, 223.5 * S + extra
        p.icon(f"slot{i + 1}_icon", cx, cy)
        p.put(f"slot{i + 1}_hs", cx - 26 * S, cy - 24 * S, 52 * S, 48 * S)


def tile_places(h):
    """The tiles' (x, y), and how many show."""
    top, bottom = 46 * S, h - 34 * S
    rows = 3 if 3 * TILE + 2 * TILE_GAP <= bottom - top + 1 else 2
    spare = bottom - top - rows * TILE - (rows - 1) * TILE_GAP
    y0 = top + max(0, spare / 2 - 8 * S)
    return [(MARGIN + c * (TILE + TILE_GAP), y0 + r * (TILE + TILE_GAP)) for r in range(3) for c in range(COLUMNS)], rows * COLUMNS


def buttons(p):
    for i, (x, y) in enumerate(tile_places(p.h)[0], start=1):
        n = f"tile{i}_"
        x, y = round(x), round(y)
        for part in ("pic", "hs"):
            p.put(n + part, x - TILE_INSET, y - TILE_INSET, TILE + 2 * TILE_INSET, TILE + 2 * TILE_INSET)
        p.icon(n + "icon", x + 21.5 * S, y + 23.5 * S)
        pad = 8 * S
        p.mid(n + "value", y + TILE - 44 * S, x + pad, TILE - pad - 4)
        p.mid(n + "name", y + TILE - 26 * S, x + pad, TILE - pad - 4)
        p.put(n + "bar", x + pad, y + TILE - 14 * S, TILE - 2 * pad, 4)
        p.icon(n + "center", x + TILE / 2, y + 0.40 * TILE)
        p.mid(n + "text", y + TILE - 17 * S, x + 6, TILE - 12)


def entities(p):   # as close as they come; fewer of them further apart (S3Renderer::arrange)
    top, step = 46 * S, 35 * S
    for r in range(ROWS):
        n, y = f"row{r + 1}_", top + r * step
        cy = y + (step - 1) / 2
        p.icon(n + "icon", 30 * S, cy)
        p.mid(n + "badge", cy, 32 * S - 22, 44)
        for part in ("text", "value", "longtext", "shortval", "wide", "textscr"):
            p.mid(n + part, cy)
        if p.has(n + "line"):
            p.at[n + "line"][1] = round(y + step - 1)


def entities_rows(p):
    top, card, step = 44 * S, round(32 * S), 36 * S
    for r in range(ROWS):
        n, y = f"row{r + 1}_", round(top + r * step)
        cy = y + card / 2
        p.put(n + "pic", MARGIN, y, RIGHT - MARGIN, card)
        p.icon(n + "icon", 30 * S, cy)
        p.mid(n + "badge", cy, 34 * S - 20, 40)
        for part in ("text", "value", "longtext", "shortval", "wide", "textscr"):
            p.mid(n + part, cy)


def entities_cards(p):
    top, gap, step = 44 * S, 6 * S, 64 * S   # higher ones with larger texts: S3Renderer::arrange
    cw, ch = (RIGHT - MARGIN - gap) / 2, step - gap
    for k in range(CARDS):
        n, x, y = f"card{k + 1}_", MARGIN + (k % 2) * (cw + gap), top + (k // 2) * step
        mid = y + ch / 2
        p.put(n + "pic", x, y, cw, ch)
        p.icon(n + "icon", x + 24 * S, mid)
        p.mid(n + "badge", mid, x + 28 * S - 23, 46)
        tx = x + 56 * S
        p.mid(n + "text", mid - 14 * S, tx, x + cw - tx - 8 * S)
        if p.has(n + "value"):
            # a wide row's value has the card alone: the engine shows it here too
            p.mid(n + "value", mid + 11 * S, tx, x + cw - tx - 8 * S)


def system(p):
    top, bottom, gap = 44 * S, p.h - 14 * S, 6 * S
    cw, step = (RIGHT - MARGIN - gap) / 2, (bottom - top + gap) / 4
    ch = min(step - gap, 88 * S)
    for k in range(8):
        n, x = f"card{k + 1}_", MARGIN + (k % 2) * (cw + gap)
        y = top + (k // 2) * step + (step - gap - ch) / 2
        mid, tx = y + ch / 2, x + 48 * S
        for part in ("pic", "hs"):
            p.put(n + part, x, y, cw, ch)
        p.icon(n + "icon", x + 24 * S, mid)
        p.icon(n + "badge", x + cw - 16 * S, y + 16 * S)
        room = x + cw - tx - 8 * S
        p.mid(n + "text", mid - 12 * S, tx, room)
        p.mid(n + "value", mid + 12 * S, tx, room)
        p.mid(n + "top", mid - 18 * S, tx, room - 18 * S)
        p.mid(n + "line1", mid, tx, room)
        p.mid(n + "line2", mid + 18 * S, tx, room)


def settings(p):
    top, button = 44 * S, 48 * S
    step = min((p.h - 12 * S - button - 16 * S - top) / 3, 72 * S)
    for k in range(3):
        n, y = f"set{k + 1}_", top + k * step
        p.mid(n + "text", y + 14 * S)
        p.mid(n + "value", y + 14 * S)
        p.put(n + "slider", MARGIN, y + 30 * S, RIGHT - MARGIN, 30 * S)
    p.put("restart", MARGIN, p.h - 12 * S - button, RIGHT - MARGIN, button)


def weather(p):
    sy = p.h / 320
    day = lambda v: 46 * sy + (v - 46) * S
    p.put("weather_pic", 16 * S, day(46), WEATHER_DAY, WEATHER_DAY)
    first = [n for n in p.eu if n in ("line_arrow", "high_line") or n.startswith("low")]
    second = [n for n in p.eu if n in ("high_arrow", "high") or n.startswith("mlow")]
    p.slide(first, 128, lambda v: round(day(96)) + v - 96)
    p.slide(second, 128, lambda v: round(day(119)) + v - 119)
    p.mid("condition", day(120), 128 * S, RIGHT - 128 * S)
    gap = 9 * S
    w, h = (RIGHT - MARGIN - 2 * gap) / 3, 56 * S
    for k in range(6):
        n, x, y = f"chip{k + 1}_", MARGIN + (k % 3) * (w + gap), 166 * sy + (k // 3) * 64 * S
        p.put(n + "pic", x, y, w, h)
        p.icon(n + "icon", x + 20 * S, y + h / 2)
        p.mid(n + "value", y + 19 * S, x + 38 * S, w - 44 * S)
        p.mid(n + "text", y + 41 * S, x + 38 * S, w - 44 * S)


def qr(p):
    top, line = 40 * S, 24 * S
    side = min(p.h - 32 * S - 2 * line - 2 * S - top, W - 2 * MARGIN)
    p.put("qr_area", (W - side) / 2, top, side, side)
    for k in range(2):
        p.put(f"caption{k + 1}", MARGIN, top + side + 2 * S + k * line, RIGHT - MARGIN)


def light(p):
    room0, room1 = 48 * S, p.h - 14 * S
    tall = min(room1 - room0, SLIDER[1])
    top = room0 + (room1 - room0 - tall) / 2
    side_x, gap = RIGHT - SIDE, (tall - 3 * SIDE) / 2

    def tile(n, x, y):
        for part in ("pic", "hs"):
            p.put(n + part, x - TILE_INSET, y - TILE_INSET, SIDE + 2 * TILE_INSET, SIDE + 2 * TILE_INSET)
        p.icon(n + "icon", x + SIDE / 2, y + SIDE * 0.40)
        p.mid(n + "text", y + SIDE * 0.75, x + 4, SIDE - 8)
    for k in range(3):
        tile(f"side{k + 1}_", side_x, top + k * (SIDE + gap))
    tile("power_", MARGIN, top + tall - SIDE)
    cx = MARGIN + SIDE / 2
    p.icon("icon", cx, top + SIDE / 2)
    p.mid("value", top + SIDE / 2 + 38 * S, cx - 51 * S, 102 * S)
    p.put("swatch", cx - 26 * S, top + tall - SIDE / 2 - 26 * S, 52 * S, 52 * S)
    for n in ("slider", "temp_slider"):
        p.put(n, W / 2 - SLIDER[0] / 2, top, *SLIDER)
    p.put("wheel_pic", W / 2 - WHEEL / 2, top + (tall - WHEEL) / 2, WHEEL, WHEEL)


def media(p):
    middle, disc, top = p.h - 68 * S, 84 * S, 48 * S
    foot = middle - disc / 2 - 16 * S
    side = min(180 * S, foot - top)
    x, y = 24 * S, top + (foot - top - side) / 2
    p.put("art_pic", x, y, side, side)
    p.icon("art_icon", x + side / 2, y + side / 2)
    tx = x + 180 * S + 20 * S
    by = y + (side - 106 * S) / 2
    for n, cy in (("track", 22), ("artist", 60), ("album", 93)):
        p.mid(n, by + cy * S, tx, RIGHT - tx)
    cx = W / 2
    p.put("play_hs", cx - disc / 2, middle - disc / 2, disc, disc)
    for n, k in (("prev", -1), ("next", 1)):
        p.icon(n + "_icon", cx + k * 95 * S, middle - 1)
        p.put(n + "_hs", cx + k * 95 * S - 38, middle - 38, 77, 77)
    d = 48 * S
    for n, dx in (("fav", MARGIN), ("volume", RIGHT - d)):
        p.put(n + "_pic", dx, middle - d / 2, d, d)
        p.icon(n + "_icon", dx + d / 2, middle, 0)
        p.put(n + "_hs", dx - 4 * S, middle - d / 2 - 6 * S, d + 8 * S, d + 12 * S)


def cover(p):
    room = p.h - 74 * S
    art = min(room, 260 * S)
    down = (room - art) / 2
    text = lambda v: 40 * p.h / 320 + (v - 40) * S + down
    p.put("draw_hs", 14 * S, 44 * S + down, 150 * S, art)
    x = 188 * S
    p.mid("value", text(68), x, RIGHT - x)
    p.mid("state", text(108), x + 2, RIGHT - x - 2)
    p.icon("moving_icon", x + 14 * S, text(134))
    p.mid("moving", text(133), x + 30 * S, RIGHT - x - 30 * S)
    w, gap, key = (RIGHT - x - 16 * S) / 3, 8 * S, 64 * S
    foot = 44 * S + down + art - key
    for name, y in (("btn", foot - 48 * S), ("foot", foot)):   # with presets under them, without
        for k in range(3):
            left = x + k * (w + gap)
            p.put(f"{name}{k + 1}_hs", left, y, w, key)
            p.icon(f"{name}{k + 1}_icon", left + w / 2, y + key / 2)
    for k in range(3):
        left, y = x + k * (w + gap), foot + key - 34 * S
        p.put(f"preset{k + 1}_hs", left, y, w, 34 * S)
        p.mid(f"preset{k + 1}", y + 17 * S, left + 8, w - 16)


def cover2(p):
    left, bx, top, gap = 20 * S, RIGHT - 116 * S, 48 * S, 16 * S
    w = (bx - gap - left - gap) / 2
    pick = (bx - gap - left - 2 * 8 * S) / 3
    for k in range(3):
        p.put(f"pick{k + 1}_hs", left + k * (pick + 8 * S), top, pick, 34 * S)
    y = top + 82 * S
    for k in range(2):
        x = left + k * (w + gap)
        p.mid(f"value{k + 1}", top + 60 * S, x, w)
        p.put(f"draw{k + 1}_hs", x, y, w, p.h - y - 14 * S)
    h = (p.h - top - 14 * S - 24 * S) / 3
    for k in range(3):
        y = top + k * (h + 12 * S)
        p.put(f"btn{k + 1}_hs", bx, y, 116 * S, h)
        p.icon(f"btn{k + 1}_icon", bx + 58 * S, y + h / 2)


def covers(p):
    all_h, row_h, rows = 58 * S, 42 * S, COVER_ROWS
    step = 46 * p.h / 320 * 0.8 + 46 * S * 0.2
    y = 40 * S   # in the middle of the height where there is one sheet (S3Renderer::arrange)
    p.put("all_hs", MARGIN, y, RIGHT - MARGIN, all_h)
    p.put("all_mini", 22 * S, y + (all_h - 32) / 2, 26 * S, 30 * S)
    p.mid("all_text", y + all_h / 2, 58 * S, 80 * S)
    bw, bh = 92 * S, 46 * S
    for k, part in enumerate(("up", "stop", "down")):
        x = RIGHT - 8 * S - (3 - k) * bw - (2 - k) * 8 * S
        p.put(f"all_{part}_hs", x, y + (all_h - bh) / 2, bw, bh)
        p.icon(f"all_{part}", x + bw / 2, y + all_h / 2)
    first = 104 * S
    key = 34 * S
    kx = RIGHT - 8 * S - 3 * key - 16 * S
    for r in range(rows):
        n, y = f"row{r + 1}_", first + r * step
        mid = y + row_h / 2
        p.put(n + "hs", MARGIN, y, RIGHT - MARGIN, row_h)
        p.put(n + "mini", 22 * S, mid - 16, 26 * S, 30 * S)
        p.mid(n + "text", mid, 58 * S, kx - 66 * S - 58 * S)
        p.mid(n + "value", mid, kx - 68 * S, 60 * S)
        for k, part in enumerate(("up", "stop", "down")):
            x = kx + k * (key + 8 * S)
            p.put(f"{n}{part}_hs", x, mid - key / 2, key, key)
            p.icon(n + part, x + key / 2, mid)
    w = (RIGHT - MARGIN - 16 * S) / 3
    for k in range(3):
        p.put(f"preset{k + 1}_hs", MARGIN + k * (w + 8 * S), first, w, row_h)


def thermostat(p):
    widths = {1: 120, 2: 110, 3: 96, 4: 90}
    scale = {n: min(S * 1.15, (W - 24 * S) / (n * w + (n - 1) * 10)) for n, w in widths.items()}
    row = 32 * scale[3]
    middle = p.h - 12 * S - row / 2   # of the modes
    top, bottom = 36 * S, middle - row / 2 - 10 * S
    br = 26 * S
    bx = 18 * S + br
    above, below = 119, 108
    k = min(S * 1.3, (W / 2 - (bx + br + 10 * S)) / above, (bottom - top) / (above + below))
    cy = top + (bottom - top - (above + below) * k) * 0.45 + above * k
    cx = W / 2
    side = 2 * round(112 * k + 18)   # the engine's beads are as thick as in the design
    p.put("ring_hs", cx - side / 2, cy - side / 2, side, side)
    p.mid("now", cy - 19 * k, cx - 88 * k, 176 * k)
    p.mid("target", cy + 35 * k, cx - 88 * k, 176 * k)
    p.put("state_hs", cx - 75 * k, cy + 58 * k - 12, 150 * k)
    p.put("power_hs", cx - 48 * k, cy + 78 * k, 96 * k, 30 * k)
    for n, x in (("minus", bx), ("plus", W - bx)):
        p.icon(n, x, cy, 0)
        p.put(n + "_hs", x - 28 * S, cy - 28 * S, 56 * S, 56 * S)
    for n, w in widths.items():
        w, gap, h = w * scale[n], 10 * scale[n], 32 * scale[n]
        left = cx - (n * w + (n - 1) * gap) / 2
        for i in range(n):
            p.put(f"m{n}{i + 1}_hs", left + i * (w + gap), middle - h / 2, w, h)


def keypad(p):
    top0, bottom, edge0 = 44 * S, p.h - 20 * S, 24 * S
    step = min((bottom - top0) / 4, (W - 2 * edge0 - 192 * S - edge0) / 3)
    lw = min(260 * S, W - 3 * edge0 - 3 * step)
    left = edge0 + (W - 3 * edge0 - 3 * step - lw) / 3
    top = top0 + (bottom - top0 - 4 * step) / 2
    row = lambda k: top + step * (k + 0.5)
    for i in range(12):
        x, y = W - left - (3 - i % 3) * step, row(i // 3) - step / 2
        for n in (f"k{i + 1}", f"k{i + 1}_hs"):
            p.put(n, x, y, step, step)
        p.icon(f"k{i + 1}i", x + step / 2, y + step / 2, 0)
    p.put("state_hs", left, row(0) - 15, lw)
    p.put("typed", left, row(1) - 17, lw, 32)
    p.put("message", left, row(1) - 15, lw)
    p.icon("back", left + lw - 18 * S, row(1))
    p.put("back_hs", left + lw - 40 * S, row(1) - step / 2, 40 * S, step)
    h, gap = min(46 * S, step - 6 * S), 8 * S
    half = (lw - gap) / 2

    def full(n, r):
        p.put(n, left, row(r) - h / 2, lw, h)

    def pair(a, b, r):
        p.put(a, left, row(r) - h / 2, half, h)
        p.put(b, left + half + gap, row(r) - h / 2, half, h)
    full("b11_hs", 3)
    full("b21_hs", 2)
    full("b22_hs", 3)
    pair("b31_hs", "b32_hs", 2)
    full("b33_hs", 3)
    pair("b41_hs", "b42_hs", 2)
    pair("b43_hs", "b44_hs", 3)


PAGES = {f.__name__: f for f in (home, home_clock, buttons, entities, entities_rows, entities_cards, system, settings,
                                 weather, qr, light, media, cover, cover2, covers, thermostat, keypad)}


def places(page, source, height):
    """name -> [x, y, w, h] of a page's fields (`source`: the design's) on a page so high."""
    p = Page(source, height)
    common(p)
    if page in PAGES:
        PAGES[page](p)
    return p.at
