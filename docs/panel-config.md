# Panel configuration

Everything a panel shows (pages, buttons, entries, the home screen) is one
JSON document, stored on the panel and edited in its web interface (tab
*Panel*). One firmware serves every room; the rooms differ only in this file.
[`esp32/demo/config.json`](../esp32/demo/config.json) is an example with every page type of the NSPanel, the one the
[demo](https://bruestel.github.io/ohpanel/demo/) shows; [openHAB items for the example](openhab-items.md) has the
items it names, as an `.items` file.

States and labels come from openHAB: the panel subscribes to every item the
configuration names and shows openHAB's formatted value (`displayState`: the
item's pattern, MAP transformation or option label, with unit). The
configuration therefore says *which* item goes *where*; how a value is
written can be set as well, see [Formatting values](#formatting-values).

## The pages at a glance

<table>
<tr>
<td width="25%" valign="top"><a href="#home-screen"><img src="images/screens/display-home.png" alt="Home screen" width="200"></a><br><b><a href="#home-screen">Home screen</a></b><br>clock, weather, values, shortcuts<br><sub>NSPanel · Pro Gen2 · Pro 1st gen · S3-4848S040</sub></td>
<td width="25%" valign="top"><a href="#buttons-up-to-12-buttons"><img src="images/screens/display-buttons.png" alt="Buttons" width="200"></a><br><b><a href="#buttons-up-to-12-buttons">Buttons</a></b><br>switch, open pages, start something<br><sub>NSPanel · Pro Gen2 · Pro 1st gen · S3-4848S040</sub></td>
<td width="25%" valign="top"><a href="#light"><img src="images/screens/display-light.png" alt="Light" width="200"></a><br><b><a href="#light">Light</a></b><br>brightness, white, colour<br><sub>NSPanel · Pro Gen2 · Pro 1st gen · S3-4848S040</sub></td>
<td width="25%" valign="top"><a href="#cover"><img src="images/screens/display-cover.png" alt="Cover" width="200"></a><br><b><a href="#cover">Cover</a></b><br>blinds and awnings, alone or a group<br><sub>NSPanel · Pro Gen2 · Pro 1st gen · S3-4848S040</sub></td>
</tr>
<tr>
<td width="25%" valign="top"><a href="#thermostat"><img src="images/screens/display-thermostat.png" alt="Thermostat" width="200"></a><br><b><a href="#thermostat">Thermostat</a></b><br>the target temperature on a ring<br><sub>NSPanel · Pro Gen2 · Pro 1st gen · S3-4848S040</sub></td>
<td width="25%" valign="top"><a href="#media"><img src="images/screens/display-media.png" alt="Media player" width="200"></a><br><b><a href="#media">Media player</a></b><br>what plays, its cover, the volume<br><sub>NSPanel · Pro Gen2 · Pro 1st gen · S3-4848S040</sub></td>
<td width="25%" valign="top"><a href="#media_favorites-stations-to-choose-from"><img src="images/screens/display-favorites.png" alt="Stations" width="200"></a><br><b><a href="#media_favorites-stations-to-choose-from">Stations</a></b><br>stations and playlists to choose from<br><sub>NSPanel · Pro Gen2 · Pro 1st gen · S3-4848S040</sub></td>
<td width="25%" valign="top"><a href="#entities-a-list-of-states"><img src="images/screens/display-entities-cards.png" alt="List of values" width="200"></a><br><b><a href="#entities-a-list-of-states">List of values</a></b><br>as a list, cards or rows<br><sub>NSPanel · Pro Gen2 · Pro 1st gen · S3-4848S040</sub></td>
</tr>
<tr>
<td width="25%" valign="top"><a href="#weather"><img src="images/screens/display-weather.png" alt="Weather" width="200"></a><br><b><a href="#weather">Weather</a></b><br>the forecast, a day a sheet<br><sub>NSPanel · Pro Gen2 · Pro 1st gen · S3-4848S040</sub></td>
<td width="25%" valign="top"><a href="#keypad"><img src="images/screens/display-keypad.png" alt="Keypad" width="200"></a><br><b><a href="#keypad">Keypad</a></b><br>an alarm system, a door code<br><sub>NSPanel · Pro Gen2 · Pro 1st gen · S3-4848S040</sub></td>
<td width="25%" valign="top"><a href="#qr"><img src="images/screens/display-qr.png" alt="QR code" width="200"></a><br><b><a href="#qr">QR code</a></b><br>the guest WiFi to scan<br><sub>NSPanel · Pro Gen2 · Pro 1st gen · S3-4848S040</sub></td>
<td width="25%" valign="top"><a href="#image"><img src="images/screens/camera.svg" alt="Image" width="200"></a><br><b><a href="#image">Image</a></b><br>a camera's snapshot<br><sub>NSPanel · Pro Gen2 · Pro 1st gen · S3-4848S040</sub></td>
</tr>
<tr>
<td width="25%" valign="top"><a href="#video"><img src="images/screens/camera.svg" alt="Video" width="200"></a><br><b><a href="#video">Video</a></b><br>a camera's stream, a clip<br><sub><del>NSPanel</del> · Pro Gen2 · Pro 1st gen · <del>S3-4848S040</del></sub></td>
<td width="25%" valign="top"><a href="#spotify"><img src="images/screens/pro-120/spotify.jpg" alt="Spotify" width="200"></a><br><b><a href="#spotify">Spotify</a></b><br>playlists, albums and search, on Sonos and Connect<br><sub><del>NSPanel</del> · Pro Gen2 · Pro 1st gen · <del>S3-4848S040</del></sub></td>
<td width="25%" valign="top"><a href="#system"><img src="images/screens/display-info.png" alt="Info" width="200"></a><br><b><a href="#system">Info</a></b><br>network, versions, memory<br><sub>NSPanel · Pro Gen2 · Pro 1st gen · S3-4848S040</sub></td>
</tr>
</table>

Struck through: not on that panel. The *Pro 1st gen* is the NSPanel Pro 120 and the NSPanel Pro 86,
the *S3-4848S040* the [ESP32-S3-4848S040](esp32-s3-4848s040.md) (Guition, Sunton, JCZN).

## What works on which panel

| | NSPanel | Pro Gen2 | Pro 1st gen | S3-4848S040 |
|---|:---:|:---:|:---:|:---:|
| Pages: [buttons](#buttons-up-to-12-buttons), [entities](#entities-a-list-of-states), [cover](#cover), [light](#light), [thermostat](#thermostat), [keypad](#keypad), [media](#media), [stations](#media_favorites-stations-to-choose-from), [weather](#weather), [QR code](#qr), [image](#image), [info](#system) | ✓ | ✓ | ✓ | ✓ |
| Page: [video](#video), a camera's stream | – | ✓ | ✓ | – |
| Page: [spotify](#spotify), a player for Sonos and Spotify Connect with the playlists of your accounts | – | ✓ | ✓ | – |
| [Home screen](#home-screen), swipe row, notifications, sounds | ✓ | ✓ | ✓ | ✓, sounds with a [speaker](esp32-s3-4848s040.md#speaker) |
| Relays | two, with hardware buttons | two, with buttons on the screen | none | none to [three](esp32-s3-4848s040.md#relays), buttons on the screen for two |
| A picture of your own as the [background](#display) | – | ✓ | ✓ | ✓ |
| Moving weather icons | – | ✓ | ✓ | ✓ |
| Tiles that start an app | – | ✓ | ✓ | – |
| Brightness by the light sensor, waking as someone comes close | – | ✓ | ✓ | – |

## Conventions

- Every member called `item` is an openHAB item name and is subscribed
  automatically. Item names consist of `A-Z a-z 0-9 _`.
- `icon` is a [Material Design Icons](https://pictogrammers.com/library/mdi/)
  name, e.g. `desk-lamp` (the display font contains all of them; the
  release is in `shared/design/icon-meta.json`, `tools/update_mdi.py` brings a newer
  one). Names an older release used and the current one keeps as an alias
  still work. Besides MDI the panel has its own icons, all named
  `ohpanel-...` (category "OHpanel" in the icon chooser, `shared/design/own_icons.py`):
  animations whose frames keep still what does not move
  (`ohpanel-equalizer-1` .. `-8`, `ohpanel-equalizer-retro-1` .. `-8` (a hi-fi
  spectrum display with peak hold), `ohpanel-speaker-wave-1` .. `-3`),
  `ohpanel-openhab` and the keypad's code places (`ohpanel-code-empty`, `ohpanel-code-typed`).
- `"icon": "openhab"` -- on a status icon, a shortcut, a home value row, a fixed entity row, a button
  tile or a weather card, each with an `item` -- is the item's icon in openHAB (its category, `door`,
  `light`, `oh:classic:battery`, `iconify:mdi:fan`, `if:mdi:fan`) as one of the panel's, changing
  with the item's state as openHAB's dynamic icons do (a door open or closed, a battery's level). On a
  group's page every member without an icon of its own shows its icon in openHAB: the metadata's
  `icon` first, then openHAB's, then the page's `icon` (also for a category the panel does not know).
  The table: [openHAB's icons on the panel](openhab-icons.md).
- `color` is a palette name (`white`, `black`, `red`, `green`, `blue`,
  `yellow`, `brown`, `grey`, `light-grey`, `dark-grey`), one of the theme's
  colours (`theme-accent`, `theme-text`, `theme-dim`, which follow the theme
  and the background; not in `display.theme` itself) or `#rrggbb`.
- Page `id`s are 1-24 characters `a-z 0-9 -`; they are what `open` and
  `swipe` refer to. `next` and `previous` are taken: a hardware button steps
  through the swipe row with them.
- Strings shown on the display are cut to what the display field holds.
- **Panel** says which panels a member does something on: `all`, or only `NSPanel` (the ESP32, EU and US),
  `NSPanel Pro` (both generations) or `Pro Gen2`. A table without this column, a page type without a line *Panels*:
  all. A panel takes a configuration with members of another and keeps them, they do nothing there: one configuration
  for all.

## Schema

[`panel-config.schema.json`](panel-config.schema.json) (JSON Schema 2020-12) describes the configuration for both
panels, the ESP32 NSPanel and the NSPanel Pro: a configuration of one can be taken to the other. An editor that
knows JSON Schema (VS Code, for one) completes and checks a file with it. The ESP32 checks a configuration with
its own code (`esp32/components/panel/src/Schema.cpp`: a schema validator would not fit the panel); the NSPanel Pro
checks it against the schema itself. What a schema cannot say both check in code: a page that is opened exists,
each page id once (not `settings`; `info` only for the info page), the swipe row's page types, a rule without a
condition last, a thermostat's `max` above its `min`, each melody plays, a tone names a melody that exists.

The cases in [`shared/test/cases.json`](../shared/test/cases.json) run on both (`esp32/test/host/schema_test.cpp` and the
NSPanel Pro's `ConfigSchemaTest`): each valid one taken, each other refused with an issue at its path. A change to
the configuration goes to the schema, to `Schema.cpp` and into a case, so the two do not drift apart.

## NSPanel Pro

*Panels: NSPanel Pro*

The NSPanel Pro takes the same configuration. Where it can do more or does it otherwise:

| Member | |
|---|---|
| `display.screen.control` | `"ohpanel"` or `"ewelink"`: who drives the screen, OHpanel or the eWeLink app; by default OHpanel when it is the panel's interface |
| `display.screen.auto_brightness` | the brightness in use by the light sensor, between `brightness_dark` (1 to 100, default 20) and `brightness_bright` (1 to 100, default 100) instead of `brightness`; brightest from about 160 lux |
| `display.screen.wake_on_approach` | someone coming close counts as a touch (the proximity sensor; default `true`): a dimmed or dark screen wakes and its time to dim starts anew; `false` keeps it dark until touched, for a panel that would light up at everyone passing by |
| `home.relay_style` | how home shows the relays (the Gen2 has two and no buttons for them): `label` the ESP32's label with a bar under it, a touch on it switching; `pills`, `tiles` (icon, state and name), `switches` (a row with a switch), `framed` (a key in a dark frame with a bar lit in the accent, after the eWeLink app's), `stacked` (a key without a frame, its icon above the name, a bar across), `gradient` (a card filled with a gradient from the accent while on, its icon large and faint), `gradient_info` (the same, its icon in a disc, under the name on or off and the value of the relay's `info` item), `glass` (default: a frosted card, tinted in the accent while on), `fill` (a tile filled from the accent while on, fading to the right), `outline` (an edge only, filled while on), `round` (a disc with the icon at the screen's edge, the name and on or off beside it), `neon` (a thin edge, glowing in the accent while on), `app_icon` (the icon in a rounded square, filled in the accent while on, the name and on or off beside it), `dock` (both buttons one translucent bar, a mark at the top of each lit while on), `ring` (the icon in a ring, filled in the accent while on): buttons to touch, lit while on; `home.relay_height` `low` draws each of them lower; `none`: nothing, no label, no bar. A relay without an entry in `relays` shows as a button too, named by its number. The web interface's Panel page chooses it |
| `home.relays[].icon` | the relay's icon on its pill, tile or row (default `power`) |
| `display.background_picture` | a picture of your own behind the pages in place of the theme's; it stays when the theme (`background`) is changed, which then sets the colours only. Its id: the web interface sends the picture (Panel page, "Own background picture…") and sets it. A backup with the panel configuration holds the picture too. It fills the screen, its middle showing: best in the screen's own size (480 x 480 on the square panels, 1334 x 750 on the wide ones, 750 x 1334 upright); a larger one is made smaller. The NSPanel Pro and the [ESP32-S3-4848S040](esp32-s3-4848s040.md#background-pictures) have it, the NSPanel ignores it |
| `display.background_dim` | that picture darkened by so many % (0 to 90, default 0), lightened with a light theme (White), so the text on it reads well |
| `display.weather_animation` | the weather icons moving, home's and the weather page's (Meteocons' animations, drawn as vectors): how fast, in % of Meteocons' own pace (1 to 100, default 15: calm); `0`: still. The web interface's Panel page has a slider for it. The White background keeps the design's still pictures. The ESP32-S3-4848S040 has them too |

These are marked `"x-nspanel-pro"` in the schema; the ESP32 takes them and ignores them, but for the relays' buttons (`relay_style`, `relay_height`, `relays_on`, a relay's `icon` and `info`), which the ESP32-S3-4848S040 shows the same way. Those only the ESP32 reads
are marked `"x-esp32"`: `display.page_fade`, `display.cover_reveal`, `home.weather_feed` and an image
page's `pixel`; the NSPanel Pro takes them and ignores them.

- **Sound:** the speaker instead of the buzzer. The tones and melodies are the same, as sine tones; the volume
  is the panel's own, played as media, whose volume is at its top.
- **Its own screen** draws the whole configuration as the ESP32 draws its display: home (both styles), every page
  type, the swipe row, the notifications, `open_page` and `current_page`, the settings and info pages -- in the same
  design (the backgrounds made anew at its size, the same fonts and icons, the openHAB icons, the weather pictures),
  rendered smoothly and with animations. Where it does otherwise:
  - The screen is another one: square on the Gen2 and the first generation's 86 (480 x 480), wide or upright on the 120
    (1334 x 750, 750 x 1334). Each part of a page stays as the design has it, the room a taller screen has goes between
    them; lists, cards and sheets hold as many rows as fit; a button page and the media favourites three
    rows of four where they fit (not with home's buttons on every page).
  - It has no front buttons: the relays' buttons on home (`relay_style`) take their place -- a tap, two or three taps
    and a hold do what the ESP32's presses do (`double`, `triple`, `hold`, `events`, `open: next` / `previous`).
  - Tiles, shortcuts and the home buttons' `double`, `triple` and `hold` may start an app (`app`) installed on the
    panel; tiles and shortcuts may switch a relay (`relay`, the Gen2's). Back to OHpanel: OHpanel's handle at the
    screen's left edge (a tap is Back, a long press brings OHpanel up).
  - The first generation has no relays: home shows the buttons configured in `home.relays` (up to two, as the
    Gen2's, `relay_style` the same), each switching its `item` only, lit while the item is on; `relay` does nothing.
    `page_fade` does nothing (the pages slide).
  - The info page shows the panel's model and its processor (load, temperature) where the ESP32 shows its display
    design and its PSRAM; the IP card opens the network page as there.
  - The media page's volume opens as a card over the player; a cover fades in softly, `cover_reveal` does
    nothing.
  - A QR code takes the room the page has.
- Its web interface's Panel page is the ESP32's editor (a copy of the ESP32 page's panel tab,
  android/panel-editor, kept in step with it by hand: its sync.sh shows what changed since), with
  what the NSPanel Pro has otherwise: the preview drawn by the panel itself (its own screen's code, at its size, with
  the configuration not yet saved), its screen (the eWeLink app's or OHpanel's, the light and proximity sensors), the
  buttons on home (`relay_style`, an icon and a value per button; the first generation's switch items only), the
  weather pictures moving; what it does not have is left out (`page_fade`).
- Its web interface reads `display.screen` with `proximity` and `light` (which sensors the panel has) and
  `ewelink` (the eWeLink app's own screen settings, which live there): they are not part of the configuration
  and are not kept.

## Top level

| Member | Type | |
|---|---|---|
| `version` | `1` | required; a document with another version is refused |
| `display` | object | language and formats of the display texts, see below |
| `home` | object | the home screen, see below |
| `swipe` | array of page ids | the pages reached by swiping, in this order, round from the last to the first. The **first is the start page**: the panel starts there and goes back to it (close cross, `home_after`); it has no close cross unless it is home. Home is only in the row if named (`"home"`); without a row: home alone. Allowed: `buttons`, `entities`, `weather`, `qr`, `image`, `video` (NSPanel Pro only), `thermostat` and `keypad` pages and `info`; a list's or the weather's sheets come before the next page. On a thermostat a swipe on the ring sets the target instead; a thermostat and a keypad show no page dots. Other pages open from a tile or a shortcut |
| `pages` | array of pages | every other page |

## Formatting values

Where a value of an item shows (value rows on home, the info lines, the
rows of an entities page), `format` sets how it is written, and `factor`
scales a number first. Without them the panel shows what openHAB formats.

| `format` | |
|---|---|
| a pattern with `%` | the panel writes the value itself, see below |
| any other text | shown instead of the value, e.g. in a rule: `{"equals": "1", "format": "On"}` |
| `"date"`, `"time"`, `"datetime"` | a Unix timestamp in a Number item as date and/or time, in the formats of `display` (a DateTime item with a pattern in openHAB needs none of this) |

A pattern is written as openHAB's state patterns are:

| Placeholder | writes | 21.456 °C | 12345.6 W |
|---|---|---|---|
| `%.1f` | the number with 1 decimal (`%.0f` rounded, up to `%.6f`; `%f`: 6) | `21,5` | `12345,6` |
| `%d` | the number rounded to a whole one | `21` | `12346` |
| `%,.0f` | a `,` after the `%` groups thousands | `21` | `12.346` |
| `%unit%` | the item's unit from openHAB (of a Quantity; `%` of a Percent item) | `°C` | `W` |
| `%s` | the state as openHAB sends it (`OPEN`, `21.456 °C`) | | |
| `%%` | a percent sign | | |

Anything else is written as it is: `"%.1f %unit%"` → `21,5 °C`,
`"Battery %d%%"` → `Battery 87%`, `"%,.0f W"` → `12.346 W`. The separators
follow `display.language`: German writes `21,5` and `12.346`, English `21.5`
and `12,346`. A `%f` or `%d` of a state that is no number writes openHAB's
text instead. At most 48 characters.

`factor` multiplies the number before it is written: `0.001` with
`"%.2f kW"` shows a power in W as `12,35 kW`. `%unit%` stays the item's unit,
so a pattern names the new one; without a pattern a scaled number shows
without a unit (with `decimals` where there is one).

A value row on home shows a plain number large with its unit small beside it;
with a `format` it shows the whole text instead.

## Display

| Member | Panel | Type | |
|---|---|---|---|
| `language` | all | `en` (default), `bg`, `cs`, `da`, `de`, `el`, `es`, `et`, `fi`, `fr`, `ga`, `hr`, `hu`, `it`, `lt`, `lv`, `mt`, `nb`, `nl`, `pl`, `pt`, `ro`, `sk`, `sl`, `sv` | language of the texts the panel itself writes (on/off, weekdays, months, "no value", the info, settings, cover and thermostat words) and how it writes numbers: `1,234.5` (en, ga, mt), `1.234,5` (de, da, el, es, hr, it, nl, ro, sl), `1 234,5` (bg, cs, et, fi, fr, hu, lt, lv, nb, pl, pt, sk, sv) |
| `date_format` | all | string | how dates are written; default: the language's own, short enough for the home screen (`%a, %e %b` "Mon, 5 Oct", `%a, %e. %b` "Mo, 5. Okt.", `%a %e %b` "lun 5 oct", `%a %-d.%-m.` "ma 5.10." ...); e.g. `%a, %e. %b %y` ("Mo, 5. Okt. 26") or `%d/%m/%Y` |
| `time_format` | all | string | e.g. `%H:%M` (default, "09:35"), `%-H:%M` ("9:35"), `%I:%M %p` ("01:35 PM") or `%-I:%M %p` ("1:35 PM"); with `%p` the display shows AM/PM small above the minutes |
| `home_after` | all | number | seconds without a touch (on the screen or a button) after which another page goes back to the start page (the swipe row's first, home unless the row begins with another one); not a media or Spotify page while its player plays (paused, it counts from then), a [video](#video) with `keep_on` or a clip while it plays, nor a keypad with `stay`; default 60, 0: never; at most 3600 |
| `page_fade` | NSPanel | number | a swipe to another page fades the screen out and in again, that many ms each way (in 4 steps), hiding how the display draws the new page; default 0 (not), at most 1000 |
| `background_picture` | NSPanel Pro | string | a picture of your own in place of the background's, by its id; the ESP32-S3-4848S040 too |
| `background_dim` | NSPanel Pro | number | that picture darkened by so many %, 0 to 90 (default 0); the ESP32-S3-4848S040 too |
| `weather_animation` | NSPanel Pro | number | the weather icons moving, in % of Meteocons' own pace (default 15; 0: still); the ESP32-S3-4848S040 too |
| `cover_reveal` | NSPanel | string | how the media page's cover appears: `dissolve` (in a random order, the default), `center` (from the middle outwards), `sharpen` (blurred first, 8 x 8 and then 4 x 4 points averaged, then sharp; a third more to draw), `wipe` (row by row from the top) |
| `screen` | all | object | the screen's brightness, see below |
| `sound` | all | object | the buzzer: a tone for touches and notifications, their volumes, an item that plays one, see below |
| `notifications` | all | `{"item", "wake_and_keep_on"?}` | a String item whose new states show as notifications, see below |
| `open_page` | all | `{"item"}` | a String item: a page id set on it opens that page, see below |
| `start_page` | all | `{"item"}` | a String item: while its state is the id of a page in the swipe row, that page is the start page, see below |
| `current_page` | all | `{"item"}` | a String item the id of each page that opens is sent to, see below |
| `background` | all | background id | the picture behind every page: `aurora` (default), `dunes`, `forest`, `black`, `white`: the backgrounds of the display design, listed in `esp32/boards/nspanel/nextion/display-manifest-<variant>.json`. **White** is a light one: black on white, a tile that is on marked by a ring in the accent -- see [White](#the-white-background). One the design does not have (`candy`, before 0.25.0) shows as the default |
| `theme` | all | `{"accent", "text", "dim"}`, each a colour (see above) | the colours the panel draws with; each one left out is the background's own (Aurora: a light blue accent, white text, light grey dim). `accent` marks what is active or chosen: lit buttons and icons, sliders, the chosen pill, the thermostat's ring, the QR code; `text` is the texts' colour; `dim` the quieter ones: the date, small labels, inactive icons. The web interface's *Display* card picks them, and resets one to the background's |

`texts` (words of your own in place of the language's) from older configurations is still accepted and does nothing.

`display.screen` sets how bright the screen is and when it is off:

| Member | Panel | Type | |
|---|---|---|---|
| `brightness` | all | number or `{"value", "item"}` | % while in use, 1 to 100 (default 85) |
| `idle_brightness` | all | number or `{"value", "item"}` | % once nothing touched the panel for `idle_after` seconds, 0 to 100 (default 60); 0: off |
| `idle_after` | all | number or `{"value", "item"}` | seconds, 0 to 3600 (default 60); 0: never idle |
| `night` | all | `{"from", "to"}` or `{"item"}` | off at night, once idle: by the clock (`"23:00"` .. `"06:00"`, across midnight too) or while a Switch item is ON |
| `wake` | all | `{"item"}` | while this item is ON (a Switch: a motion sensor, a doorbell; a Contact: OPEN), the screen is on as if touched all the while, at night too; `idle_after` counts from when it goes off; on the NSPanel Pro while OHpanel drives the screen (`control`) |
| `control` | NSPanel Pro | `"ohpanel"`, `"ewelink"` | who drives the screen, OHpanel or the eWeLink app |
| `auto_brightness`, `brightness_dark`, `brightness_bright` | NSPanel Pro | boolean, number, number | the brightness in use by the light sensor, between the two |
| `wake_on_approach` | NSPanel Pro | boolean | someone coming close counts as a touch (the proximity sensor): a dimmed or dark screen wakes and its time to dim starts anew. `false`: it stays dark until touched, for a panel that would light up at everyone passing by (in a hallway, say) |

Off (at night, or idle at 0 %), the display shows a black page; a touch on
it only wakes the screen (it presses nothing) and opens home. The two front
buttons switch as always but leave it off. A number with an
`item` (a Dimmer or Number) is kept in step with it: what openHAB says wins,
also after a restart, and is kept in the configuration; a change made here
(the web interface) is sent to the item.

With `wake` a motion sensor lights the screen as someone comes near:
`"wake": {"item": "Hall_Motion"}`. A screen it wakes opens home, as a touch
does (a keypad page with `stay` stays). An item that only gets a command
(a rule's `sendCommand(Panel_Wake, ON)`) works too, with `expire` to switch it
back: `Switch Panel_Wake { expire="2m,command=OFF" }`.

`display.sound` sets what the buzzer plays: by default a tone for each notification and a soft click for a touch.

| Member | Type | |
|---|---|---|
| `touch` | tone or melody | played by a touch that does something: a button, a tile, a key, the close cross, a card closed; not a swipe or a slider. Default `click` (soft); `none`: silent |
| `touch_volume` | number or `{"value", "item"}` | the touch's volume, %, 0 to 100 (default 12); 0: silent |
| `notifications` | `{"info"?, "warning"?, "alert"?}`, each a tone or melody | played as a notification of that level shows (`display.notifications`): on a screen that is on, or one it wakes; one that waits for a touch on a screen that is off (at night, idle at 0 %) is quiet. `none`: silent. Default `rising`, `falling`, `alarm` |
| `notification_volume` | number or `{"value", "item"}` | the notifications' volume and that of `play`'s tones, %, 0 to 100 (default 65); 0: silent |
| `play` | `{"item"}` | a String item: a tone's name or a melody set on it plays it, see below |
| `melodies` | object: name → melody (RTTTL) | melodies of your own, at most 8, see below; `touch`, `notifications` and `play` take their names as a tone's |

A volume with an `item` (a Dimmer or Number) is kept in step with it as the numbers of `display.screen`: what
openHAB says wins, a change in the web interface is sent to the item.

The tones: `click` (short and soft, for touches), `tick` (short and bright), `beep`, `double`, `triple`
(two and three beeps), `rising`, `falling` (three notes up or down), `ding-dong`, `alarm` (two notes in turn,
about a second), and `none`. A tone that comes while another plays cuts it off. The web interface's *Sound*
part plays each on the panel before it is saved.

```json
"sound": {"touch": "click", "touch_volume": {"value": 30, "item": "Panel_Touch_Volume"},
          "notifications": {"info": "none", "warning": "double"}, "notification_volume": 80,
          "play": {"item": "Panel_Sound"}}
```

A tone's name set on `play`'s item plays it at `notification_volume`, or at the volume after a `|`
(`ding-dong|30`, 0 to 100); the panel then sets the item to NULL, so a rule sees it done and the same tone can
be played again. What the panel does not know (a tone, a volume) is left on the item. The state the item has
when the panel starts was set while the panel was away: it is set to NULL and plays nothing.

```
// openHAB rules (DSL): the doorbell rings on the panel, softly at night; touches silent at night
Panel_Sound.sendCommand(if (now.getHour >= 22 || now.getHour < 7) "ding-dong|20" else "ding-dong")
Panel_Touch_Volume.sendCommand(0)
```

A melody in RTTTL, the notation of the old mobile phones' ringtones, plays as well, with a volume after a `|` too:

```
Panel_Sound.sendCommand("ode_to_joy:d=4,o=6,b=120:e,e,f,g,g,f,e,d,c,c,d,e,e.,8d,2d|40")
```

It has three parts, split by `:`: a name, the defaults and the notes. The defaults are `d`, a note's length as a
fraction of a whole note (1, 2, 4, 8, 16, 32; default 4), `o`, its octave (3 to 8; default 6) and `b`, quarters a
minute (20 to 900; default 63). Each note is `[length]note[#][.][octave]` (the dot may also come after the octave):
the note `c`, `d`, `e`, `f`, `g`, `a`, `b` (or `h`), `#` a semitone higher, `.` half as long again, `p` a pause;
`8c#7.` is a dotted eighth C sharp in octave 7. `a4` is 440 Hz. The name and the defaults may be left out
(`::c,e,g`). At most 400 notes and pauses; blanks and upper case do not matter. Each note ends in a short break, so that two of
the same are heard as two. The buzzer is loudest from octave 6 up (about 1 to 4 kHz); lower notes come out quieter.

`melodies` keeps up to 8 melodies under names of your own: 1 to 24 of `a`-`z`, `0`-`9`, `-` and `_`, beginning
with a letter, and none of a tone's names (nor `none`). Each can be the tone of a touch or of a
notification's level, and the play item plays it by its name (`doorbell|30`). Each must be a melody, at most 2048
characters; the configuration is not saved otherwise.

```json
"sound": {"notifications": {"alert": "siren"},
          "melodies": {"doorbell": "westminster:d=4,o=6,b=100:e,g#,f#,2b5,e,f#,g#,2e",
                       "siren": "siren:d=8,o=7,b=200:c,a6,c,a6,c,a6,c,a6"}}
```

The web interface's *Sound* tile edits them, checks each as it is typed, plays each on the panel before it is saved
(■ stops it; `POST /api/v1/sound` with `"tone": "none"`), and has examples to start from, all of them public domain: Korobeiniki, *Für Elise*, *Ode to Joy*, *In the Hall of the Mountain King*,
*The Entertainer* and the Westminster chimes. Melodies in RTTTL are found in many places on the internet; mind that
a song may be protected by copyright.

`display.notifications.item` names a String item; each new state of it shows
as a card over the page on screen (the page stands still under it) until a
touch anywhere closes it; the touch does nothing else. The state is
`level|title|text`, `level|text`, `title|text` or just `text`; the level,
`info` (blue, default), `warning` (yellow) or `alert` (red), colours the
card's bar and title. The text wraps; a written `\n` breaks the line. An
empty state or NULL takes the card away.

`wake_and_keep_on` sets which ones wake the screen (off at night, or idle):
`info`, `warning` or `alert`, that level and higher, or `never` (the default).
One that wakes it keeps it on, at its brightness in use, until the card is
closed; one below wakes nothing, and its card shows once a touch wakes the
screen (that touch closes nothing).

```json
"notifications": {"item": "Panel_Notify", "wake_and_keep_on": "alert"}
```
A touch that closes the card sets the item to NULL: a rule sees it read (and
may send the next one), every panel showing it takes it away, and the same
text can be sent again. The state the item has when the panel starts shows
nothing.

```
// an openHAB rule (DSL)
Panel_Notify.sendCommand("warning|Window open|The bathroom window has been open for 30 minutes.")
```

Several sources, one after the other: each keeps its text in an item of its
own, and a rule passes the next one on whenever the panel's item is free.

```
// String Notify_Fridge, Notify_Door: a source's text, empty when it is over
rule "Notifications to the panel, one at a time"
when
    Item Notify_Fridge changed or Item Notify_Door changed or Item Panel_Notify changed to NULL
then
    if (Panel_Notify.state != NULL && Panel_Notify.state.toString != "") return;   // one shows
    val next = if (Notify_Fridge.state.toString != "" && Notify_Fridge.state != NULL) Notify_Fridge
               else if (Notify_Door.state.toString != "" && Notify_Door.state != NULL) Notify_Door
               else null
    if (next === null) return;
    Panel_Notify.sendCommand(next.state.toString)
    next.postUpdate("")   // passed on: read once it is closed
end
```

`display.open_page.item` names a String item; a page id set on it (a
configured page, `home`, `info` or `settings`) opens that page, from wherever
the panel is, and wakes the screen. The close cross then goes to the start
page. Once the page is open the panel sets the item to NULL: a rule sees it
done, and the same page can be asked for again. An id the panel does not know
is left on the item. The state the item has when the panel starts was asked
for while the panel was away: it is set to NULL and opens nothing.

```
// an openHAB rule (DSL): the alarm's keypad when the door opens while it is armed
Panel_Page.sendCommand("alarm")
```

`display.start_page.item` names a String item; while its state is the id of a
page in the swipe row, that page is the start page:
`home_after` goes back to it, a screen woken shows it, it has no close cross,
and the close cross of other pages goes to it. Empty, NULL, UNDEF or an id the
panel does not know: the swipe row's first, as configured. A panel showing the
start page when it changes goes to the new one at once; on another page it goes
there later, as always. Only the row's pages, so a swipe still reaches the
others. A rule sets it for a while, or `expire` on the item clears it:

```
// the fermentation page while brewing, until tomorrow 6:00 (openHAB DSL rule)
Panel_StartPage.sendCommand("cellar")
createTimer(now.plusDays(1).withHour(6).withMinute(0), [ | Panel_StartPage.postUpdate("") ])
```
```
String Panel_StartPage { expire="12h,state=" }   // or: back after 12 hours
```

`display.current_page.item` names a String item; the id of each page that
opens (a configured page, `home`, `info` or `settings`) is sent to it as a
command: by a touch, a swipe, `open_page` or going back to the start page
after `home_after`. A rule triggered by *received command* sees
every opening; the same page drawn again (a configuration saved) is not sent.
While the screen is off (the black page) nothing is sent; woken, the page it
shows is sent again. The boot and setup pages are not sent.

```
// an openHAB rule (DSL): the amplifier on when the media page "speaker" opens
rule "Amplifier on with the panel's media page"
when
    Item Panel_CurrentPage received command
then
    if (receivedCommand.toString == "speaker") Amplifier_Power.sendCommand(ON)
end
```

The formats use these placeholders: `%a`/`%A` weekday short/long, `%b`/`%B`
month short/long, `%d` day with two digits, `%e` day, `%m` month as number,
`%y`/`%Y` year with two/four digits, `%H` hour 00-23, `%I` hour 01-12, `%M`
minute, `%p` AM/PM, `%%` a percent sign; a `-` after the `%` drops the leading
zero of a number (`%-H`, `%-I`, `%-d`, `%-m`). They apply to the clock and date on
the home screen, weather dates and fields with `format`. Values openHAB
formats itself (`displayState`) keep openHAB's format.

Long names take room. The date on the home screen has 165 px on the EU panel
and the US panel turned on its side, 296 px on the upright US panel. A date too
wide for its font (26 px) is drawn smaller, in 22 or 18 px; only one too wide
even then ends in "…". On the upright US panel `%A, %e %B` ("Wednesday, 23
September") fits in nearly every language in the full size; on the others
`%A %e` ("dimanche 28", "Wednesday 23") does, a long month mostly only smaller.
The web interface offers formats with long names and, under "Own format…", any
of the placeholders above; its preview shows the date as the panel does.

## The White background

`"background": "white"` is the one light background, for eyes that find light text on dark hard to read
(astigmatism: bright parts on dark smear). Black text on white, the quieter parts (date, units, arrows) black too.
Every tile is the same light grey with black text; a tile that is **active** shows a ring in the accent colour -- any
accent, also one of your own (`display.theme.accent`) -- where the dark backgrounds show it white, instead of
turning its colours round. So a button that is on has one, and one with `"always_active": true` too (a button that
opens a page, kept lit to stand out); one without an item and without `always_active` has none. The pills stay
filled in the accent with white text.

What would not read on white is drawn otherwise: the weather icons in their line style with black lines, the
palette's `yellow` as orange, `white` as black and `light-grey` as dark grey; a badge's text stays white, the boot
logo's words are dark.

## Home screen

| NSPanel | Pro Gen2 | Pro 1st gen (120) |
|:---:|:---:|:---:|
| <img src="images/screens/display-home.png" alt="NSPanel" height="170"> | <img src="images/screens/pro-gen2/home.jpg" alt="NSPanel Pro Gen2" height="170"> | <img src="images/screens/pro-120/home.jpg" alt="NSPanel Pro 120" height="170"> |

The start page, unless the swipe row begins with another one (see `swipe`). Taken out of the row, its clock,
weather, status icons and info lines do not show; the hardware buttons still switch, only their labels are gone.

| Member | Panel | Type | |
|---|---|---|---|
| `style` | all | `normal`, `clock` | `normal` (default): the clock top right, the weather, value rows, info lines, the shortcuts in three rows of four. `clock`: the clock large across the width (to read from across the room), the date and the weather (an icon and the temperature) in one line under it, the shortcuts in one row, each at a place of its own (shortcuts 1 to 7, upright 1 to 5; those after them do not show in this style); the status icons and the relays as before, no value rows and no info lines. Needs the display design of 0.27.0 |
| `relays` | all | up to 3 relays | what the two hardware buttons do, see below; the third is the ESP32-S3-4848S040's: home does not show it, the others leave it out |
| `relay_style` | NSPanel Pro | `label`, `pills`, `tiles`, `switches`, `framed`, `stacked`, `gradient`, `gradient_info`, `glass`, `fill`, `outline`, `round`, `neon`, `app_icon`, `dock`, `ring`, `none` | how the relays' buttons show on its screen, the ESP32-S3-4848S040's too (default `glass`; `glass` a frosted card tinted in the accent while on, `fill` filled from the accent while on, `outline` an edge only, filled while on, `round` a disc at the screen's edge, the name beside it); a label that does not fit is drawn up to a fifth smaller, only then cut |
| `relay_height` | NSPanel Pro | `high`, `low` | the buttons' height (the ESP32-S3-4848S040's too): every look alike: `high` (default) 84 px, `low` 60 px, the page above it that much more room; `label` and `none` ignore it |
| `relays_on` | NSPanel Pro | `home`, `all` | where the relays' buttons show (the ESP32-S3-4848S040's too): `home` (default) on home only, `all` on every page too, at the bottom (the page above them that much smaller); a Gen2 set up anew (no configuration yet) starts with `all` |
| `values` | all | up to 2 value rows | below the weather: an icon and a value each, `{"item", "icon"?, "color"?, "format"?, "factor"?, "decimals"?, "value_style"?}` (`indoor_temperature: {item}` is the older name of the first, with a house as its icon) |
| `outdoor_temperature` | all | `{item, decimals?}` | beside the weather icon, large, on the clock's line; a temperature as weather apps show it (`17°`) |
| `outdoor_high`, `outdoor_low` | all | `{item, decimals?}` | today's high and low under it, on the date's line, each after an arrow (`↑22° ↓9°`, the high first as on the weather page; up to `-12°` each), e.g. items linked to a weather add-on's daily forecast for today (OpenWeatherMap: `forecastToday#max-temperature` / `#min-temperature`); not in the style `clock` (its items are not subscribed then) |
| `weather_feed` | NSPanel | `{item, codes}` | today's icon, high and low (and the temperature now) from the days a rule writes to one item, as a weather page's `feed` (see [`weather`](#weather)); a value set with its own item above still counts |
| `weather_icon` | all | `{item, codes}` | an item holding a weather condition code; `codes` names the code set of the openHAB channel the item is linked to (`shared/design/weather-icons.json`): `openweathermap` (default; OpenWeatherMap and Open-Meteo `icon-id`: `01d`, `10n`, ...), `openweathermap-condition` (OpenWeatherMap `condition-id`, 200 ... 804), `weathercompany` (`iconCode` 0 ... 47), `meteoblue` (`condition`, pictocode 1 ... 17), `smhi` (`symbol_code`), `fmi` (FMI `weather-id`), `wmo` (Open-Meteo `weather-code`), `darksky` (Pirate Weather `icon-id`, Visual Crossing `icon`), `bom` (Australia's Bureau of Meteorology `icon_descriptor`: `sunny`, `partly_cloudy`, `shower`, ...). The icons are [Meteocons](https://github.com/basmilius/weather-icons) (fill). |
| `weather_page` | all | page id | opened by tapping the weather icon |
| `clock_page` | all | page id | opened by tapping the clock or the date |
| `status_icons` | all | up to 10 indicators | the small icons in the top row |
| `shortcuts` | all | up to 12 indicators | the large icons, three rows of four, numbered as read (the first four the top row, right-aligned); each may `open` a page, tapped while it is shown; on the NSPanel Pro instead start an app (`"app": "com.spotify.music"`, without `icon` it shows the app's own) or switch a relay (`"relay": 1` or `2`, the Gen2's; the ESP32's too), one of the three |
| `info` | all | up to 2 lines | two text lines below the value rows, see below |

A **relay** is `{"label", "text"?, "item"?, "relay"?, "hidden"?, "open"?, "double"?, "triple"?, "hold"?, "events"?}` and describes one of the two
hardware buttons with the relay next to it. `text` (`{item, format?, factor?}`, in the web interface under
*Advanced*) takes the label from an item's state, e.g. a String item a rule writes; while that item is NULL, UNDEF
or empty, `label` shows.
On the NSPanel Pro and the ESP32-S3-4848S040 a relay has an `icon` too (its button's, default `power`) and `info`
(`{item}`: a value beside on or off, `relay_style` `gradient_info`); on its first generation, without relays, a
button acts on its `item` only and `relay` does nothing.

- without `item`, the button switches the relay directly;
- with `item` (a Switch), the relay is exposed to openHAB through that item:
  the button switches the relay at once and sends `ON`/`OFF` to the item, and
  the item switching (UI, rules, voice) switches the relay. A press while
  openHAB is unreachable still switches the relay; after the reconnect the
  panel sends its state to the item instead of taking the stale one. The item
  needs no binding or Thing; a plain `Switch` item is enough, e.g.
  `Switch Office_Panel_Relay1 "Office light (panel)"`;
- `"relay": false` leaves the relay alone: the button only acts on the item
  (e.g. a smart bulb on a permanently powered circuit);
- `"relay": {"item": "..."}` gives the relay an item of its own (a Switch), and
  button and relay are independent of each other: only that item switches the
  relay, no press does. The button acts on `item`, like with `"relay": false`;
  without `item` it does nothing and the bar shows the relay. For a load that
  must not be switched at the wall, such as a heating contact or a pump:

  ```json
  "relays": [
    {"label": "Heating", "relay": {"item": "Heating_Contact"}},
    {"label": "Scene", "item": "Evening_Scene", "relay": {"item": "Pump"}}
  ]
  ```

`"open"` (a page's id, or `settings`, `info`) makes the button open that page: a press
wakes the screen (at night too: one presses it to look) and shows the page, nothing
else. No press switches the relay then: it is left alone, or follows an item of its
own with `"relay": {"item": "..."}`; `"item"` does not go with it. For a page one
wants at hand, such as the departures:
`{"label": "Bus", "open": "departures", "relay": {"item": "Hall_Light"}}`.

`"open": "next"` and `"open": "previous"` step through the swipe row instead: the
next page, or the one before, as a swipe brings it (on its first sheet), around
past either end; from a page not in the row, its first page (its last). A screen
that is off is only woken, on the start page as by a touch. Two buttons
`{"label": "Back", "open": "previous"}, {"label": "Next", "open": "next"}` page the
panel by hand.

`"hidden": true` shows nothing of it on home, neither the label nor the bar; the
button and the relay work as configured, unseen:
`{"relay": {"item": "Heating_Contact"}, "hidden": true}` is a relay only openHAB
sees.

**More than a press** (in the web interface under *Advanced*): `double`, `triple` and `hold` say
what the button does pressed twice, three times in a row or held (0.8 s), each one of what a press
does:

- `{"relay": true}` switches the button's relay, also one a press leaves alone (one that follows an item of its
  own, `"relay": {"item"}`: that item is sent `ON` or `OFF`, the relay follows it; the web interface does not offer
  it for a button that "does nothing", whose load must not be switched at the wall);
- `{"item": "..."}` toggles an item, as a tile does;
- `{"open": "..."}` opens a page, or `next` / `previous` in the swipe row;
- `{"app": "..."}` starts an app (an Android package, the NSPanel Pro's).

`events` names an item (a String) that is sent every press as a command, as Tasmota names them:
`SINGLE`, `DOUBLE`, `TRIPLE`, `HOLD` and `CLEAR` (let go after a hold), for a rule on "received
command"; without openHAB they are lost. A single press still does what the button does, and pressed
twice or three times with nothing set for it, each press does. With `double`,
`triple` or `events` a single press waits a third of a second for the next one before it acts;
without them it acts at once, as before. A hold counts only with `hold` or `events`; else a press up
to 2 s is a press and a longer one nothing. Both buttons together and the right one held 15 s stay
the recovery (a hold may act before). For example
`{"label": "Light", "item": "Hall_Light", "double": {"open": "departures"}, "hold": {"item": "Hall_All_Off"}}`.

The relays keep their state through a restart or power cut; with an item,
openHAB's state takes over once the panel is connected. An item that is NULL
or UNDEF (openHAB restarting, before its persistence restores it) switches
nothing: the relay stays as it is and the panel tells openHAB its state, as a
command, which a rule on "received command" sees too.

A relay with an item of its own has no way back at the wall: while openHAB or
the network is away it stays as it is, on as well, and after a power cut it comes
back as it was.

**Switching a relay from openHAB or another computer.** A relay is switched
through its item: the entry's `item` (the button switches it too), or an item
of its own with `"relay": {"item": "..."}` (only that item switches it; the
button does something else or nothing). The panel has no command of its own for
it. In openHAB, the item is switched like any other (a rule, the UI, voice);
from another computer through openHAB's REST API, with an API token:

```sh
curl -X POST -H "Content-Type: text/plain" -H "Authorization: Bearer <token>" \
     -d ON https://<openhab>:8443/rest/items/Panel_Relay1
```

A relay as a momentary switch (on for a moment, then off again: a door opener,
an air conditioner's button) needs nothing on the panel either: openHAB's
`expire` switches the item back, e.g.
`Switch Panel_Relay1 "Aircon button" { expire="1s,command=OFF" }`. The panel
follows the item, so the relay is on for that second.

An **info line** has three fields, `left`, `main` and `right` (e.g. tram line,
destination, departure), each `{"item", "format"?, "factor"?}` or `{"text"}`, the left
one also `{"icon"}`. Each may have a text `color`; the left one may be a
badge, a rounded box in the colour `bg` (e.g. the line number in the line's
colour; a palette colour, another one becomes the nearest of them). While the
right field is empty, the main text takes its place too. A text too long for
its field ends in "...".

Without an item, a value row, the outdoor temperature and the weather icon do
not show.

An **indicator** is `{"icon", "interval"?, "blink"?, "color"?, "item"?, "show"?, "on"?, "open"?, "value_style"?, "visible"?}`
(`value_style`: rules on the item's state that set another icon, colour or blinking, see the entities page).
`visible`, as a sitemap's visibility, shows it only while another item is on, `{"item": "Burner"}`, or while that
item's state matches one condition, `{"item": "Power", "above": 100}` (`equals`, `above`, `below`, `at_most`,
`at_least`, or a DateTime item's date near: `within_days` with `from` / `until`, as `on`); an item not known yet (or
NULL) hides it. A button takes `visible` too: hidden, its place is empty.
`blink` (200 to 2000 ms) makes one icon blink: shown and hidden that long each
(the web interface offers 0.25, 0.5, 1, 1.5 and 2 s); not with several icons.
`icon` may be a list of 2 to 8 icons, shown in turn every `interval` ms (200 to
5000, default 500) while the indicator shows: `["equalizer", "poll"]` for a
playing speaker, `["ohpanel-speaker-wave-1", "ohpanel-speaker-wave-2",
"ohpanel-speaker-wave-3"]` (series whose icons keep still what does not move;
`volume-low/-medium/-high` jump, MDI centres each on its own). `show` is
`"always"` (default without an item) or `"when_on"` (default with an item:
visible while the item is on). The item is on when its state is ON, OPEN, PLAY
or a number above 0, or, with `on`, when it is the state given there or one
of a list (`"on": "PLAYING"` for a player's String item, `["PLAYING",
"BUFFERING"]`), which then replace the usual ones; or with a limit, when its
number is beyond it: `{"above": 7}` (`below`, `at_least`, `at_most`), in the
item's unit, e.g. an icon only while more than 7 W flow; or, for a DateTime item,
while its date is near: `{"within_days": 1, "from": "15:00", "until": "12:00"}`
counts as on from 15:00 the day before until 12:00 on the day itself (as a
date rule, see the entities page) -- a bin icon only before the collection.
The editor offers all four, the states as chips, and shows how the item's state counts right now;
it shows the field only where it does something (shown while on). A shortcut
opens its page whenever it is shown: with `"show": "always"` always, with
`"when_on"` while its item is on. `open_when_off` from older configurations is
still accepted and does nothing.

## Pages

Every page has `id`, `type` and `title` (optional for `system`). The types:

### `buttons`: up to 12 buttons

| NSPanel | Pro Gen2 | Pro 1st gen (120) |
|:---:|:---:|:---:|
| <img src="images/screens/display-buttons.png" alt="NSPanel" height="170"> | <img src="images/screens/pro-gen2/buttons.jpg" alt="NSPanel Pro Gen2" height="170"> | <img src="images/screens/pro-120/buttons.jpg" alt="NSPanel Pro 120" height="170"> |

The smallest one:

```json
{"id": "kitchen", "type": "buttons", "title": "Kitchen",
 "buttons": [{"label": "Light", "icon": "lightbulb", "item": "Kitchen_Light"}]}
```

`buttons` is an array of up to 12 entries; `null` leaves a slot empty, so the
others keep their place. The ESP32 shows the first 8 (two rows of four); the NSPanel Pro all 12, in three rows where
they fit, else the ninth on a second sheet.

| Member | Panel | | |
|---|---|---|---|
| `label` | all | string | |
| `icon`, `color` | all | | |
| `item` | all | item | the item the button shows and acts on |
| `action` | all | `toggle`, `command`, `open`, `app`, `relay`, `none` | default: `open` if `open` is set, else `toggle` if there is an item, else `none`; `app` is the NSPanel Pro's (the ESP32 does nothing) |
| `command` | all | string | sent to the item for `action: command`, e.g. `dock`, `ON`, `50` |
| `open` | all | page id | opened by the button (cover, light, media, entities, qr ...) |
| `app` | NSPanel Pro | Android package | the app `action: app` starts, e.g. `com.spotify.music` (the web interface lists the panel's apps); without `icon` the tile shows the app's own icon, in colour |
| `relay` | NSPanel, Pro Gen2 | `1`, `2`, `3` | the relay `action: relay` switches (the ESP32's and the NSPanel Pro Gen2's; the first generation has none), as its home button's `"relay": true` does (one following an item of its own: that item is sent `ON` / `OFF`); the tile is lit while the relay is on, its state line on / off; `confirm` asks first; not a relay whose home button leaves it alone (`"relay": false`): a tap does nothing then |
| `value` | all | `on_off`, `percent`, `none` | what the state line above the name shows (`percent` with a bar); default by the item, whatever the button does: `percent` for one in % (a dimmer, a rollershutter), `on_off` for a switch or a contact, else `none` |
| `always_active` | all | bool | draw the button active regardless of the item's state |
| `value_style` | all | rules (see below) | by the item's state: `"active": true / false` draws the button active or not (else its state decides: `on`, else ON / OPEN / above 0), `"layout": "corner" / "center"` places its icon (else its own `layout`), `color` the icon's colour, `blink`, `icon` another icon, e.g. `[{"above": 65, "active": true, "color": "red"}]`; `always_active` still wins |
| `layout` | all | string | `corner` (default): the icon top left, the name on the bottom line, the state (`value`) above it and, for a value in %, a bar below; `center`: the icon in the middle of the tile, large (48 px), the name centred under it, no state |
| `confirm` | all | `true` or an object | asks before the button switches (`toggle`, `command`): `true` the standard question (the label as the title, "Switch on?" / "Switch off?" / "Carry this out?", *Yes* and *Cancel* in the display language), or a question of one's own; see *Asking before a button switches* below |

Instead of `buttons`, a page may take the members of an openHAB group as its
tiles, say to see which lights are on and switch them off:

| Member | | |
|---|---|---|
| `group` | item | an openHAB group; its members that are a Switch, Dimmer or Color (or a group of those) become tiles that toggle them, the others are left out; with their labels from openHAB, eight on a sheet (swipe for more, in the swipe row too) |
| `metadata`, `label` | | name, sort, hide the members and give each an icon of its own as on an entities page (the metadata's value as the name, `order`, `hidden=true`, `icon`), see there; without one a member shows its icon in openHAB (see Conventions) |
| `icon`, `color`, `value_style` | | apply to every tile |
| `only_on` | bool | only the members that are on as the page opens (and those whose state is not known yet). A tile switched off stays, grey, until the page opens again, so the tiles do not move under a finger; a light that comes on meanwhile shows then too |
| `confirm` | `true` or an object | every tile asks before it switches, as a button's `confirm` (also on a page with `buttons`: a button's own `confirm`, `false` too, wins) |

```json
{"id": "lights-on", "type": "buttons", "title": "Lights on", "group": "gLights",
 "icon": "lightbulb", "only_on": true}
```

**Asking before a button switches** (`confirm`), for what should not go by a touch in passing: the garage door,
the alarm. The panel draws the question over the page, on the QR page's design: the title, an icon, the question,
two buttons. *Yes* switches; *Cancel*, the close cross or no answer within `timeout` go back without switching.
`"confirm": true` asks the standard question; an object asks one's own, each key optional:

| Key | Value | |
|---|---|---|
| `title` | text | default: the button's label |
| `text` | text | the question; default "Switch on?" / "Switch off?" / "Carry this out?" in the display language |
| `icon`, `icon_color` | icon, colour | a large icon above the question |
| `yes` | `{"label", "color"}` | the button that switches: default "Yes" in the theme's accent |
| `no` | `{"label"}` | the one that does not: default "Cancel" |
| `timeout` | seconds, 5 ... 120 | back without switching (default 30) |

In `title` and `text`, `{label}` is the button's label and `{to}` what it switches to ("On" / "Off" in the display
language, or its `command`), so one question on a group's page serves all of its tiles:

```json
{"label": "Garage", "icon": "garage", "item": "Garage_Door",
 "confirm": {"text": "Switch {label} {to}?", "icon": "garage-open", "icon_color": "yellow",
             "yes": {"label": "Do it", "color": "red"}}}
```

### `entities`: a list of states

| NSPanel | Pro Gen2 | Pro 1st gen (120) |
|:---:|:---:|:---:|
| <img src="images/screens/display-entities-list.png" alt="NSPanel" height="170"> | <img src="images/screens/pro-gen2/entities-list.jpg" alt="NSPanel Pro Gen2" height="170"> | <img src="images/screens/pro-120/entities-list.jpg" alt="NSPanel Pro 120" height="170"> |

The smallest one:

```json
{"id": "washer", "type": "entities", "title": "Washing machine",
 "rows": [{"item": "Washer_State", "label": "State", "icon": "washing-machine"}]}
```

Fixed `rows`, a `group`, or a `feed`:

| Member | | |
|---|---|---|
| `rows` | array of rows (`null` = empty line) | |
| `group` | item | an openHAB group; its members become the rows, with their labels from openHAB, and new members appear by themselves |
| `feed` | `{item, ask?, refresh?, timeout?}` | a String item whose state is the whole list as JSON, written by a rule; the panel asks for it as the page opens, see [A list from one item](#a-list-from-one-item-feed) |
| `metadata` | string | with `group`: a namespace of the members' item metadata (e.g. `plant`) that names, sorts and hides them and gives the rules their thresholds, see below |
| `label` | string | with `metadata`: the row's label as a template of it, e.g. `{room} > {short_name}` (`{value}` the metadata's value, `{key}` a key of its config, `{label}` the item's label); default: the metadata's value |
| `icon`, `color`, `value_color`, `value_style`, `format`, `factor` | | with `group`: apply to every row; with `feed`: `icon`, `color` and `value_color` for rows without their own |
| `style` | `list`, `cards`, `rows` | how the rows look (default `list`): `list` an icon, the label and the value right-aligned, a thin line between rows (7 a sheet); `cards` two columns of cards, the label small above the value (8 a sheet); `rows` each row on a card of its own (7 a sheet) |
| `wide` | bool | the wide layout (longer values, no labels column; with `cards`: the value without its label) |
| `scroll` | bool | a label too long for its field scrolls instead of ending in "..." (`list` and `rows`; values and wide rows still end in "...": the display scrolls 10 texts a page at most) |

A **row** is `{"item", "label"?, "icon"?, "badge"?, "color"?, "value_color"?, "value_style"?, "format"?, "factor"?, "wide"?}`;
`color` is the icon's, `value_color` the value's (a matching rule's colour comes first);
`badge` is a line badge in the icon's place, as on the stops: one to three letters and digits (`"badge":
"S12"`, `"12"`, `"RE5"`) on a band of the icon's colour, cut out of it, rounded at its ends; every number up
to 999 and a letter or two with digits fit every style. Since the display design of 0.27.0 a badge has a field
of its own, reaching to the label, and is larger (in the style `rows` too), and all badges of a page are as
wide as its widest, their characters in the middle; with an older design it is smaller, in the icon's field, as
wide as its characters. A rule's icon still comes first;
`"wide": true` puts this row alone in the wide layout (a day's date above its lessons, say);
`"scroll"` decides for this row whether a label too long for its field scrolls (else the page's `scroll` counts).
Without a label the item's openHAB label is used (its name while openHAB has not told it yet). The panel asks
for it as it starts and again as the page opens, if it has had it longer than a minute: openHAB tells nobody
when a label changes, so a label changed in openHAB shows the next time the page opens.

`format` and `factor` write the value as [Formatting values](#formatting-values)
says. More rows than fit on the display are shown on further sheets of the
same page: swiping left brings the next, right the one before, and dots at
the bottom show which.

With `group` the rows are the group's direct members, sorted by label.
The panel asks openHAB for them each time the page opens (openHAB tells
nobody when a group gains a member), and their states come like any other
item's.

With `metadata` as well, each member's metadata in that namespace counts:
a namespace of its own rather than one of the panel's, so that other clients
(an app, a rule) can read the same values:

- `order` (a number) sorts the rows; members without come last, by label;
- `hidden=true` leaves the member out (it stays in the group for others);
  without it, the member is shown;
- `icon` (an icon's name) is the member's own instead of the page's; a rule's
  icon still comes first;
- `badge` (a line badge: one to three letters and digits, e.g. `S12`) shows in place of the icon;
- any other key is there for the `label` template and for the rules'
  thresholds: `"at_most": "@critical"` compares with the member's `critical`;
- a member without metadata there shows its item label, and rules with a
  `@` threshold do not match it.

Plant sensors, for instance, in a `.items` file:

```
Group gPlantsIndoor "Plants indoor"
Number:Dimensionless Plant_Ficus_Moisture "Soil moisture" (gPlantsIndoor)
    { plant="Ficus" [room="Living room", short_name="Ficus", warn=25, critical=20, order=4] }
```

```json
{"id": "plants-indoor", "type": "entities", "title": "Plants indoor", "style": "rows",
 "group": "gPlantsIndoor", "metadata": "plant", "label": "{room} > {short_name}", "icon": "sprout",
 "value_style": [{"at_most": "@critical", "color": "red"}, {"at_most": "@warn", "color": "yellow"},
                 {"color": "green"}]}
```

A rule's `color` is the value's; the row's icon takes a rule's colour only
from its `icon_color`.

`value_style` is a list of **rules**, checked in order, the first match wins:

| Rule | matches when |
|---|---|
| `{"below": n, ...}` | the numeric state is below `n` |
| `{"above": n, ...}` | the numeric state is above `n` |
| `{"at_most": n, ...}` | the numeric state is `n` or below |
| `{"at_least": n, ...}` | the numeric state is `n` or above |
| `{"equals": "s", ...}` | the raw state equals `s` (e.g. `"ON"`, `"OPEN"`) |
| `{"within_days": n, ...}` | a date (DateTime state or Unix timestamp) is at most `n` days from today (0 = today); with `"from": "HH:MM"` only from that time on the first of those days, with `"until": "HH:MM"` only before that time on the date's own day |
| `{...}` | always: the fallback, as last rule |

A rule with an `"item"` of its own tests that item's state instead of the field's own: the heating's icon grey
while the burner is off, `{"item": "Burner", "equals": "OFF", "color": "grey"}`. A field whose rules all name an
item needs none itself; it is drawn again as any of them changes.

A bin to put out the evening before and to bring in the morning of: `{"within_days": 1, "from": "17:00", "until": "08:00", "color": "yellow"}` matches from 17:00 the day before until 08:00 on the day itself. The panel looks at such rules again every minute.

`below`, `above`, `at_most`, `at_least` and `within_days` compare numbers: a
rule with a text there is refused when the configuration is saved, except
`"@key"` in the first four, a group member's metadata (see `metadata` above). A state that is no number
(or NULL) matches none of them.

A rule sets what shows while it matches, at least one of:

- `color`: the text's or icon's colour;
- `blink`: 200 to 2000 ms, shown and hidden that long each;
- `icon`: another icon (where the field shows one: a row's icon, a value
  row's icon on home, a status icon or shortcut);
- `icon_color`: the colour of the icon beside the value: a value row's on
  home, an entity page's row (its `color` is the value's);
- `format`: another [format](#formatting-values) for the value (where one
  shows), with the rule's own `factor` (default 1): the field's `format` and
  `factor` do not count while the rule matches.

`value_style` works on an entity row (or the page, with `group`), on a value
row on home (the colour is the value's, number and unit; it blinks with its
icon), on an
info line's field with an `item`, and on a status icon or shortcut, e.g.

```json
{"item": "Window_Office", "icon": "window-closed-variant", "show": "always",
 "value_style": [{"equals": "OPEN", "icon": "window-open-variant", "color": "red", "blink": 500}]}
```

A power in W, as kW from 1000 W on and red from 3000 W on:

```json
{"item": "PV_Power", "icon": "solar-power", "format": "%.0f W",
 "value_style": [{"above": 3000, "format": "%.1f kW", "factor": 0.001, "color": "red"},
                 {"above": 999, "format": "%.1f kW", "factor": 0.001}]}
```

#### A list from one item (`feed`)

For a list a rule makes up, such as the next buses at the stops nearby, one
String item holds all of its rows as JSON. The rule writes the whole list at
once, so the page never shows half of an old one and half of a new one, and
the number of rows is the rule's to choose.

```json
{"id": "buses", "type": "entities", "title": "Departures", "style": "rows", "icon": "bus",
 "feed": {"item": "Bus_Departures", "refresh": 60}}
```

| `feed` | | |
|---|---|---|
| `item` | String item | holds the list (required) |
| `ask` | bool | the panel asks for the list (default `true`); `false`: it only shows what a rule writes by itself |
| `refresh` | seconds | while the page shows, ask again this often: `0` (default) only as it opens, else 10 to 3600 |
| `timeout` | seconds | how long the panel waits for an answer, 2 to 120 (default 15) |

**How the panel asks.** As the page opens, and as the screen wakes on it, the
panel sends the item the command `refresh` and shows "Loading..." until a list
comes. openHAB sets the item to `refresh` with the command (autoupdate, on by
default: leave it on), so the list that follows is always a change and reaches
every panel, even when it is the same as before. A list the same as the one
shown draws nothing anew; one that differs changes only the rows that differ.
Without an answer within `timeout` the page says "No answer from openHAB",
and only that: the list it had is gone, since departures that look current
would mislead. With `refresh` the panel asks again while the page
shows, and the list stays meanwhile; a list that comes from another panel's
asking counts, so three panels on the same item ask about once per `refresh`,
not three times. A rule may also write a list whenever it likes: the panels
that show the page take it at once.

**The list.** The rows, or an object with them, a note shown above them and a
title in place of the page's:

```json
[{"label": "12 Main station", "value": "3 min"},
 {"label": "34 Fair", "value": "7 min", "value_color": "red", "icon": "tram"},
 null,
 {"label": "Line 5", "value": "cancelled today", "wide": true}]
```

```json
{"title": "Departures 14:02",
 "note": "Line 34 runs every 20 minutes today",
 "rows": [{"label": "12 Main station", "value": "3 min"}]}
```

The title (the page's `title` without one) stays while the panel asks for the
list anew, as the list does, and goes with it (no answer, an invalid list);
one too wide for the title field ends in "…".

A row has `label`, `value` (the text shown, as it is: no format), and may
have `icon`, `badge`, `color` (the icon's and the badge's), `value_color`, `wide` and `scroll`
as a fixed row; `null` is an empty line.
A list of departures, say, with the line's number in the icon's place:
`{"label": "Main station", "badge": "S12", "value": "3 min"}`. A state that
starts with `[` or `{` but is no such list (broken JSON, or an object without
`rows`) shows "Invalid list (JSON)"; the log (*Diagnostics*, tag
`feed`) says where the JSON broke. Any other text (like "No connection to the
transit API") shows as it is, so the rule can say what went wrong. The panel
takes at most 4096 bytes ("List too long" beyond) and 40 rows.

**The rule** answers every `refresh`, also when it fetches nothing new: the
panels that asked wait for it. It keeps the list it fetched last and fetches
anew only when that is old, so that panels opening the page one after the
other do not each ask the transit API:

```
String Bus_Departures "Departures"
```

```
var String lastList = null
var java.time.ZonedDateTime lastFetch = null

rule "Departures for the panels"
when
    Item Bus_Departures received command refresh
then
    // the transit API at most every 30 s: in between the list from before
    if (lastList === null || lastFetch.isBefore(now.minusSeconds(30))) {
        val raw = sendHttpGetRequest("https://transit.example/departures?stop=1234", 5000)
        if (raw === null) {
            Bus_Departures.postUpdate("No connection to the transit API")
            return
        }
        lastList = transform("JS", "departures.js", raw)   // the API's answer as the panel's rows
        lastFetch = now
    }
    Bus_Departures.postUpdate(lastList)   // always: the panels wait for it
end
```

A list kept fresh without the panel asking needs only a rule with
`Time cron "0 * * * * ?"` that writes the item, and `"ask": false` on the
page (or `ask` left on as well: the page then opens with the newest).

### `cover`

| NSPanel | Pro Gen2 | Pro 1st gen (120) |
|:---:|:---:|:---:|
| <img src="images/screens/display-cover.png" alt="NSPanel" height="170"> | <img src="images/screens/pro-gen2/cover.jpg" alt="NSPanel Pro Gen2" height="170"> | <img src="images/screens/pro-120/cover.jpg" alt="NSPanel Pro 120" height="170"> |

The smallest one:

```json
{"id": "blinds", "type": "cover", "title": "Living room", "item": "Living_Blinds"}
```

A roller shutter, a blind, an awning, a curtain, a garage door, a gate: one
(`item`), two side by side (`pair`) or a group's members as rows (`group`).

| Key | Value | |
|---|---|---|
| `item` | a Rollershutter (or Dimmer) item | the cover |
| `title` | text | optional with `item`: without it the item's metadata's `label` |
| `group` | a Group item | instead of `item`: its members as rows |
| `pair` | two `{"item", "label"?}` | instead of `item`: two covers side by side, see below |
| `style` | `shutter` (default), `screen`, `awning`, `curtain`, `garage`, `gate` | how it is drawn, its words and its arrows |
| `reverse` | bool | the item's 0 % is closed / extended (most are the other way round: 0 % open, retracted) |
| `from` | `right` (default), `left` | a gate: the side it comes in from |
| `presets` | up to 3 `{"label", "position"}` | pills at the bottom; a tap sends the position (as shown) |
| `moving` | `{item}` | an item saying `UP`, `DOWN` or `STOP` while it moves |
| `metadata` | namespace | where the items' metadata is read (default `cover`) |
| `commands` | `{"item", "stop", "open", "close"}` | what the tiles send (default `STOP`/`UP`/`DOWN`), and optionally to which item |
| `live` | bool | the position sent while the finger moves on the drawing (default: when let go) |
| `hide_slider` | bool | no drawing (a cover without a position) |

On the left the firmware draws the cover in its style, over the page's
height; on the right the position large, the state in words under it (open /
closed, retracted / extended, ...) and, while it moves, which way ("closing",
lighting its button too; told by `moving`, else by the position changing),
then up / stop / down in a row and the presets under them. The drawing: a window
with its shutter (`shutter`) or a screen with its bar (`screen`) coming down,
an awning seen from above going out over the terrace (`awning`), a curtain
from both sides (`curtain`), a garage door (`garage`), a sliding gate coming
in from the right or the left (`gate`, `from`). Dragging on the drawing sets
the position; a grip in the accent colour marks the moving edge; a jump of
more than 10 points (a binding echoing the command, a device telling its
target first) shows only once it has lasted 2.5 s, and 1 % / 99 % count as the
end.

**Two covers.** With `pair` the page shows two covers side by side, the left
and the right window of a room, each drawn large with its position over it; a
finger on one sets that one. Three pills at the top choose what up / stop /
down move: the left one, both (as the page opens) or the right one. A pill's
name is the entry's `label`, else the item's metadata's `label`, else its label
in openHAB. `style`, `reverse`, `from`, `live` and the words of `commands` are
for both; each cover's own style, `moving` and `command_item` come from its
metadata (`presets`, `moving` and `commands.item` go without `pair`). Needs the
display design of 0.28.0; an older one shows the left cover alone.

```json
{"id": "living-blinds", "type": "cover", "title": "Living room",
 "pair": [{"item": "Blind_Living_Left", "label": "Left"}, {"item": "Blind_Living_Right", "label": "Right"}]}
```

**Metadata.** What the page leaves out comes from the item's metadata in the
namespace `cover` (or `metadata`; the web interface's form shows what it finds there): `label` (the
title), `style`, `reverse`, `from`, `moving` (an item's name, for a group's members; a page of its own takes `"moving"`),
`command_item` (likewise: a page of its own takes `"commands": {"item"}`), `presets` (as text,
`"Sun=70, Shade=100"`) and, for a group's rows, `label`:

```
Rollershutter Awning_Terrace "Terrace awning" { cover=" " [style="awning", presets="Sun=60, Shade=100"] }
```

**A separate command item.** Some covers take their position on one item
(a Dimmer) and open / stop / close on another (a String item taking `open`,
`stop`, `close`). `commands.item` names that one: up / stop / down go there,
with the words of `commands` as they read (up sends `open`, also with
`reverse`), while dragging and the presets send the position to `item`.

```json
{"id": "curtain", "type": "cover", "item": "Curtain_Position", "style": "curtain",
 "commands": {"item": "Curtain_Command", "open": "open", "stop": "stop", "close": "close"}}
```

On a group page each member names its own in its metadata
(`cover=" " [command_item="Curtain_Command"]`), the words coming from the
page's `commands`; up / stop / down on the whole group then go to each
member on its own instead of to the group.

**A group** (`"group"`) shows the whole group at the top (taller, larger
buttons) and a row per member under it, four on a sheet (swipe for more),
or three when the group has presets (the page's `presets`, else the group item's
metadata, `cover=" " [presets="50 %=50, 75 %=75"]`): their pills take the first
row's place, a tap sends the position to the whole group (lit while the group
is there, if it has a state, e.g. `Group:Rollershutter:AVG`): a small drawing in the member's style (its
metadata's, else the page's `style`), its name (its metadata's `label`, else
its label), the position, and up / stop / down. A tap on a member's row
opens it as a cover page of its own; the close cross comes back.

```json
{"id": "shutters-attic", "type": "cover", "title": "Attic", "group": "gRollershutterAttic"}
```

### `light`

| NSPanel | Pro Gen2 | Pro 1st gen (120) |
|:---:|:---:|:---:|
| <img src="images/screens/display-light.png" alt="NSPanel" height="170"> | <img src="images/screens/pro-gen2/light.jpg" alt="NSPanel Pro Gen2" height="170"> | <img src="images/screens/pro-120/light.jpg" alt="NSPanel Pro 120" height="170"> |

The smallest one:

```json
{"id": "lamp", "type": "light", "title": "Lamp", "brightness": {"item": "Lamp_Brightness"}}
```

`icon`, `brightness` (`{item}`, Dimmer), optional `color` (`{item}`, Color) and
`color_temperature` (`{item}`) with `unit`, either `kelvin` (by default with an
item in K), `mired` (1,000,000 / K, as Zigbee lamps count: high is warm) or
`percent` (by default otherwise), and `min` / `max`, its ends in that unit:
by default the item's minimum and maximum in openHAB (its state description,
as many bindings set it from the lamp), else 2000 / 6500 K, 153 / 500 mired,
0 / 100 %; set them to narrow the range. The slider runs from warm (bottom) to cold whatever the unit;
`reverse` (bool) turns a percentage round (bindings differ: by default 0 % is
warm). A value in mired shows as Kelvin.

The page shows the brightness large on the left and a slider upright in the
middle, and its on / off as a tile bottom left; it switches the light's
`switch` (`{item}`, a Switch) if it has one, else the brightness item gets
`ON` / `OFF`; while the light is off the tile is dark and the slider grey. In
the colour view the colour chosen shows in the tile's place. With a colour temperature or a colour, tiles on the right choose the
view: the brightness, the colour temperature (a slider on a warm-to-cold
track; an item in K (a Number:Temperature, or above 100) goes from `min`
to `max`, any other is a percentage) or the colour (a colour wheel: a touch
sends hue and saturation as HSB, the brightness kept; it follows the finger
as it is dragged, a ring marks the colour; a light that is off is switched
on first and gets the colour once it reports back on, at its own brightness). Sliders send while they
move (every 300 ms at most) and when let go; `"live": false` only when let go.

### `thermostat`

| NSPanel | Pro Gen2 | Pro 1st gen (120) |
|:---:|:---:|:---:|
| <img src="images/screens/display-thermostat.png" alt="NSPanel" height="170"> | <img src="images/screens/pro-gen2/thermostat.jpg" alt="NSPanel Pro Gen2" height="170"> | <img src="images/screens/pro-120/thermostat.jpg" alt="NSPanel Pro 120" height="170"> |

The smallest one:

```json
{"id": "heating", "type": "thermostat", "title": "Heating", "item": "Heating_Setpoint"}
```

A room's heating (or cooling): its target temperature set on a ring.

| Key | Value | |
|---|---|---|
| `item` | a Number (Number:Temperature) item | the target temperature: what the ring and minus / plus set |
| `current` | `{item}` | the temperature now, shown large in the middle |
| `heating` | `{item}` | ON (OPEN, above 0) while it heats: "heating" under the target, in orange |
| `cooling` | `{item}` | ... while it cools: "cooling", in blue |
| `switch` | `{item, label?, icon?, locked?}` | a Switch item of its own, e.g. a heat pump's on / off or a boost: a pill in the ring's opening switches it (ON / OFF), lit while on. `label` on it (default: on / off as it is), `icon` before it (default `power`). With `"locked": true` off keeps the target: "off" instead of it, the ring grey and without its knob, no minus and plus, no mode lit (the modes can still be chosen) |
| `mode` | `{item, value_style?}` | its mode (a String, say), chosen with the pills under the ring; `value_style`: rules on its state with `"locked": true`: the target is not to be set in that mode (no minus and plus, the ring without its knob and not dragged), e.g. `[{"equals": "schedule", "locked": true}]` |
| `modes` | up to 4 `{"label", "value"}` | the pills: what each is called and what it sends to `mode`; without them the mode item's options in openHAB |
| `min`, `max`, `step` | numbers | the target's range and step; by default the item's in openHAB (its state description), else 5, 30, 0.5 |
| `unit` | up to 6 bytes | what follows the numbers instead of the degree sign and the item's unit: `%` on a dehumidifier, `°F`. Only what is shown: a command keeps the item's unit. A value now too wide with it for the large text is written smaller |
| `style` | `accent` (default), `gradient` | the ring filled in the theme's accent, or from blue to red |
| `curve` | `0.25`, `0.5` (default), `0.75`, `1`, `1.5`, `2` | the gradient: the colour at a point is its share of the ring to this power: below 1 red comes the sooner, 1 evenly, above 1 the later |

In the middle a ring of beads over three quarters of a circle, open at the
bottom, filled as far as the target with a white knob where it ends; inside
it the temperature now, the target under it ("Target 21.0 °C", as many
decimals as the step) and whether it heats or cools. Dragging on the ring sets
the target (shown at once, sent when let go); minus and plus beside it move it
a step. Under the ring the modes as pills, the one the mode item is in lit in
the accent; with no `mode` the row stays empty. A target sent shows until the
item reports it (6 s at most); a command carries the item's unit ("21.5 °C").

```json
{"id": "thermostat-kitchen", "type": "thermostat", "title": "Kitchen",
 "item": "Thermostat_Kitchen__SetpointTemperature",
 "current": {"item": "Thermostat_Kitchen__Temperature"},
 "heating": {"item": "Thermostat_Kitchen__Heating"},
 "mode": {"item": "Thermostat_Kitchen__OperatingMode"},
 "modes": [{"label": "Auto", "value": "auto"}, {"label": "Manual", "value": "manual"}, {"label": "Off", "value": "off"}]}
```

### `keypad`

| NSPanel | Pro Gen2 | Pro 1st gen (120) |
|:---:|:---:|:---:|
| <img src="images/screens/display-keypad.png" alt="NSPanel" height="170"> | <img src="images/screens/pro-gen2/keypad.jpg" alt="NSPanel Pro Gen2" height="170"> | <img src="images/screens/pro-120/keypad.jpg" alt="NSPanel Pro 120" height="170"> |

The smallest one:

```json
{"id": "alarm", "type": "keypad", "title": "Alarm", "item": "Alarm_Command",
 "buttons": [{"label": "Off", "command": "DISARM {code}"}]}
```

A code typed on the panel and sent with a button: an alarm system's modes, a door's "Open".

| Key | Value | |
|---|---|---|
| `buttons` | 1 to 4 buttons, see below | required; left of the keys (EU) or under them (US), larger the fewer there are |
| `item` | an item | where the buttons send to, unless one names its own |
| `state` | `{item, value_style?, format?, icon?, color?}` | shown over the code; its rules give the words (`format`), `icon`, `color` and `blink` |
| `text`, `icon`, `color` | | without a `state`: shown over the code instead, e.g. `"Door code"` with `lock` |
| `length` | 1 to 8 | the code's places (without: one per digit typed, up to 8) |
| `keys` | `digits` (default), `phone` | the bottom row: backspace, 0, C (clears); or `*`, 0, `#` with backspace at the end of the code's places |
| `stay` | bool | `true`: once open the page stays, an alarm panel by the door: no going back to the start page after `display.home_after`, and a screen that went off wakes on it. The close cross still leaves it. Default `false` |
| `result` | `{item}` | "Reply from openHAB": a String item a rule writes a text to, e.g. "Wrong code". If it changes within 10 s after sending, its text shows for a few seconds instead of waiting for the state. Never interpreted |

A **button** is `{"label", "icon"?, "action"?, "item"?, "command"?, "code"?, "when"?, "show_when"?}`:

| Key | |
|---|---|
| `label`, `icon` | on the button (the icon before the label) |
| `action` | `"send"` (default): sends the code, see below; `"toggle"`: switches its own `item` (ON / OFF), no code, lit while the item is on (`on`: the states that count as on, as for a status icon). Without `command`, `code` and `when` |
| `item` | where it sends to (default: the page's `item`) |
| `command` | what it sends; `{code}` is the code typed (default `"{code}"`: the code alone) |
| `code` | `false`: works without a code too (else the panel asks for one) |
| `when` | the state it leads to: lit while the state is that; after a press, "Not accepted" if the state does not get there within 6 s |
| `show_when` | a state or a list of them: the button shows only then, e.g. "Off" only while armed. The buttons that show are arranged as if there were no others. Needs `state` |

The code stays on the display until a button sends it, and shows only as
places filling, never as digits. It is forgotten after sending, after 20 s
without a key and when the page closes. The panel checks no code itself;
openHAB (a rule, an alarm binding) decides.

openHAB writes every command to its event log, a code too. A log filter keeps
it out (in `log4j2.xml`, a `RegexFilter` on the item's name in the `event`
logger).

```json
{"id": "alarm", "type": "keypad", "title": "Alarm", "item": "Alarm_Command", "length": 4,
 "state": {"item": "Alarm_State", "value_style": [
   {"equals": "DISARMED", "format": "Disarmed", "icon": "shield-off", "color": "green"},
   {"equals": "ARMED_AWAY", "format": "Armed away", "icon": "shield-lock", "color": "red"},
   {"equals": "ALARM", "format": "Alarm!", "icon": "shield-alert", "color": "red", "blink": 500}]},
 "buttons": [{"label": "Away", "icon": "shield-lock", "command": "ARM_AWAY {code}", "show_when": "DISARMED"},
             {"label": "Home", "icon": "shield-home", "command": "ARM_HOME {code}", "show_when": "DISARMED"},
             {"label": "Off", "icon": "shield-off", "command": "DISARM {code}",
              "show_when": ["ARMED_AWAY", "ARMED_HOME", "ALARM"]}]}
```

A toggle button beside the modes, e.g. the hall light (`"action": "toggle"`):

```json
{"label": "Light", "icon": "lightbulb", "action": "toggle", "item": "Hall_Light"}
```

A door: one button, the code alone to a String item a rule checks.

```json
{"id": "door", "type": "keypad", "title": "Front door", "text": "Door code", "icon": "lock",
 "buttons": [{"label": "Open", "icon": "lock-open-variant", "item": "FrontDoor_Code"}]}
```

### `media`

| NSPanel | Pro Gen2 | Pro 1st gen (120) |
|:---:|:---:|:---:|
| <img src="images/screens/display-media.png" alt="NSPanel" height="170"> | <img src="images/screens/pro-gen2/media.jpg" alt="NSPanel Pro Gen2" height="170"> | <img src="images/screens/pro-120/media.jpg" alt="NSPanel Pro 120" height="170"> |

The smallest one:

```json
{"id": "speaker", "type": "media", "title": "Kitchen", "control": {"item": "Speaker_Control"}}
```

A speaker: what plays, its cover, previous / play-pause / next, the volume,
and a star that opens a page of favourites.

| Member | |
|---|---|
| `control` | `{item}`, a Player item: play/pause, previous/next (`PREVIOUS`, `NEXT`) |
| `stop` | `{item}`, a Switch (optional): while something plays, the play button shows a square and stops instead of pausing, sending `ON` to it -- the player's stop channel (Sonos, Kodi, Squeezebox, Chromecast: `stop`); a Player item knows no STOP |
| `volume`, `mute` | `{item}` each: the volume button, which opens a card with a slider, minus, plus and the mute; the slider sends while it moves, `"live": false` only when let go |
| `track`, `artist`, `album` | `{item}` each: what plays, in three lines (the album, or the playlist) |
| `art` | `{item}`: the cover, see below |
| `favorites` | the id of a [`media_favorites`](#media_favorites-stations-to-choose-from) page: the star bottom left opens it |
| `play` | `{item}`, with `favorites`: the item a favourite's stream URI goes to, for Sonos one linked to the `playuri` channel |
| `uri` | `{item}`: what plays, as an address, for Sonos `currenttrackuri`. After a favourite's tap the panel learns the stream it plays and shows the station's name whenever that stream plays without a title worth showing: after a pause, another time. A stream is known by its address without the server and the parameters (both change from play to play). Without `uri` the panel goes by the file name a stream tells as its title. Some broadcasters name all their streams alike (`stream.mp3`), which then show no name; `uri` tells them apart |
| `icon` | what the page shows as its picture while nothing plays (default `speaker`) |
| `clock` | `true`: the time in the title's row, before the close cross, in the title's size and colour and the display's `time_format`. The title then stands a few pixels lower, level with the cross, and is cut off before the clock where the row is too short (the NSPanel US upright) |

A title that is one long word, or one with `?`, `/` or `=` is not shown: a station
without metadata reports its stream's file name (`stream.mp3?cid=...`).

`art` names an item holding the cover: its address (`http://`, `https://`, or
a path on the openHAB server, `/...`, fetched with the panel's token; for
Sonos a String item linked to `currentalbumarturl`) or the picture itself
as a `data:image/jpeg;base64,...` address (an Image item linked to
`currentalbumart`). The address is the lighter choice: openHAB sends an
Image item's every new picture through the state stream, 50 to 150 KB as
text, whether a panel shows it or not (the NSPanel Pro lets one over 64 KB
pass and fetches it when it shows it). On the NSPanel Pro the cover is a picture as
any other, as large as the page has room for; on the NSPanel, the panel loads the picture when it
changes, decodes it (JPEG, baseline or progressive; or PNG, not interlaced: Sonos sends a radio station's logo as
one, transparent parts on the box's grey), takes the square in its middle
and draws it 70 x 70 points large, each point 2 x 2 pixels, with rounded
corners: a few thousand rectangles, after everything else on the page, from
the middle outwards, in under a second. Until then, and without a cover, the
icon shows; while a favourite with a logo plays (the player shows the
station's name, see `uri`), its logo shows instead, twice its tiles' size. A
cover the speaker sends wins over the logo.

```json
{"id": "speaker", "type": "media", "title": "Kitchen",
 "control": {"item": "kitchenSpeakerControl"}, "volume": {"item": "kitchenSpeakerVolume"},
 "mute": {"item": "kitchenSpeakerMute"}, "track": {"item": "kitchenSpeakerCurrentTitle"},
 "artist": {"item": "kitchenSpeakerCurrentArtist"}, "album": {"item": "kitchenSpeakerCurrentAlbum"},
 "art": {"item": "kitchenSpeakerCurrentAlbumArtUrl"}, "favorites": "radio",
 "play": {"item": "kitchenSpeakerPlayUri"}}
```

### `media_favorites`: stations to choose from

| NSPanel | Pro Gen2 | Pro 1st gen (120) |
|:---:|:---:|:---:|
| <img src="images/screens/display-favorites.png" alt="NSPanel" height="170"> | <img src="images/screens/pro-gen2/favorites.jpg" alt="NSPanel Pro Gen2" height="170"> | <img src="images/screens/pro-120/favorites.jpg" alt="NSPanel Pro 120" height="170"> |

The smallest one:

```json
{"id": "radio", "type": "media_favorites", "title": "Radio", "stations": {"item": "Radio_Stations"}, "player": "speaker"}
```

A station catalogue as tiles, on the button pages' design: eight on a sheet,
more on further sheets (swiped), each with an icon (or the station's logo)
above its short name. A tap sends the station to the play item (`play`)
of a player and shows that player: the player whose star opened the page,
else the page's `player`, else the one media page linking it. So players in
several rooms share one catalogue, each playing on its own speaker. The
player shows the station's name as its title until the speaker tells a title
worth showing; a stream often tells none, or only its address, so the name
may stay. A button page can open the page too (`"open"`).

| Member | |
|---|---|
| `stations` | `{"item"}`: an item whose options (its commandDescription, or stateDescription) are the catalogue, `stream URI=key`, a key per station, `a-z 0-9` |
| `player` | the id of the media page a tap plays on when the page was not opened from a player |

The panel fetches the catalogue once openHAB is connected and keeps it;
openHAB tells nobody when options or metadata change, so the panel asks
again each time the page opens, showing what it has at once and redrawing
only when something changed.

What the panel shows of a station comes from the catalogue item's `ohpanel`
metadata, `stations`: a JSON object, per station's key any of

| Key | |
|---|---|
| `name` | its name, the player's title until the speaker tells its own (default: the key) |
| `short` | the name on its tile (default: `name`), about 10 characters fit |
| `icon` | an icon (default `radio`) |
| `logo` | a logo, shown instead of the icon (below) |

In an `.items` file the JSON is a string like any other: its quotes escaped
(`\"`), lines may break inside it:

```
// openHAB: the catalogue (no channel, no rule)
String RadioStations "Radio stations" {
    commandDescription=" " [options="x-rincon-mp3radio://radio.example/one.m3u=one,x-rincon-mp3radio://radio.example/news.m3u=news"],
    ohpanel=" " [stations="{
        \"one\": {\"name\": \"Radio One\", \"short\": \"One\", \"logo\": \"ATg4DybkQMPrgIHr...\"},
        \"news\": {\"name\": \"News Radio\", \"short\": \"News\", \"icon\": \"newspaper-variant-outline\"}
    }"]}
```

In the Main UI's code view of the item's `ohpanel` metadata it may be YAML
(`config: stations: one: name: Radio One ...`); the panel takes both.

A logo comes ready to draw, as a code made from a picture in the web
interface (the favourites page's form, "Stations: names, icons and logos…",
where stations are also added, removed, ordered and their keys and URIs
changed: a picture dropped in, shown as the panel will draw it, and the
command options and the metadata to copy into openHAB, as an `.items` file
writes them or for the Main UI's code view), or with `tools/station_logo.py` for scripts. Either cuts the
logo out (a plain background taken away, or `--circle` for a round logo, or
`--disc "#rrggbb"` to put a one-colour logo in white on a disc), scales it
to 56 px and reduces its colours; the panel only draws its rectangles,
laying translucent edges on the tile's colour. A code is a few KB; a logo
with fewer colours (`--colours 8`) is shorter and drawn faster.
`--preview out.png` shows how it will look on the tiles.

```
tools/station_logo.py logo.jpg --circle --preview logo-preview.png
```

```json
{"id": "radio", "type": "media_favorites", "title": "Radio",
 "stations": {"item": "RadioStations"}, "player": "speaker"}
```

### `weather`

| NSPanel | Pro Gen2 | Pro 1st gen (120) |
|:---:|:---:|:---:|
| <img src="images/screens/display-weather.png" alt="NSPanel" height="170"> | <img src="images/screens/pro-gen2/weather.jpg" alt="NSPanel Pro Gen2" height="170"> | <img src="images/screens/pro-120/weather.jpg" alt="NSPanel Pro 120" height="170"> |

The smallest one:

```json
{"id": "forecast", "type": "weather", "title": "Weather",
 "days": [{"day": 0, "icon": {"item": "Weather_Icon"}, "max": {"item": "Weather_Max"}, "min": {"item": "Weather_Min"}}]}
```

The days of the forecast, a sheet each: swiped left and right, dots at the
bottom. A sheet shows the day and its date as the title, the condition's icon,
the high and the low in one line ("↑ 16°  ↓ 11°"; with the condition in words
the line at the top and the words under it, without them beside the icon's
middle), and up to six cards of an extra (an icon, the value, a small label:
wind, rain, UV, ...).

`days` is a list of 1 to 7 days, each:

| Key | Value | |
|---|---|---|
| `day` | `0` (today) to `6` | which day it is: its date |
| `title` | text, up to 24 characters | default: Today, Tomorrow, then the weekday (in the display's language) |
| `icon` | `{item, codes}` | the condition code, as for the home screen |
| `max`, `min` | `{item}` | the high and the low, shown as degrees ("13,4°") |
| `condition` | `{item}` | the condition in words ("light rain"), under the temperatures |
| `extras` | up to 6 `{"icon", "item", "label"?, "color"?}` | the cards; `color` is the icon's |

```json
{"id": "weather", "type": "weather", "title": "Weather", "days": [
  {"day": 0, "icon": {"item": "weatherTodayConditionIconId", "codes": "openweathermap"},
   "max": {"item": "weatherTodayMaxTemperature"}, "min": {"item": "weatherTodayMinTemperature"},
   "extras": [{"icon": "weather-windy-variant", "item": "weatherTodayWindSpeed", "label": "Wind"}]},
  {"day": 1, "icon": {"item": "weatherTomorrowConditionIconId", "codes": "openweathermap"}}]}
```

A page of one day in the old form (`day`, `icon`, `min`, `max`, `condition`, `extras` on
the page itself) still works; the web interface turns it into `days` on
its first change. The home screen's `weather_page` opens the first day.

**The days from one item.** Instead of `days`, `feed` names a String item a
rule writes the days to as JSON – from any source: a weather API, a binding's
time series, BOM's forecast:

```json
{"id": "weather", "type": "weather", "title": "Weather", "feed": {"item": "Weather_Days", "codes": "bom"}}
```

```json
{"codes": "bom", "now": {"temp": 24},
 "days": [{"date": "2026-11-13", "max": 30, "min": 22, "icon": "shower", "condition": "Shower or two.",
           "extras": [{"icon": "weather-rainy", "value": "80 %", "label": "Rain"},
                      {"icon": "weather-sunny-alert", "value": "11", "label": "UV"}]}]}
```

| Key | Value | |
|---|---|---|
| `days` | up to 7 | the days, each as follows |
| `date` | `"2026-11-13"` | the local day: its title (today, tomorrow, the weekday) and date; days before today are left out, so a list from yesterday still starts today. Without it the first day is today |
| `max`, `min` | number | degrees, shown whole ("30°"); a text is shown as it is |
| `icon` | code | a condition code of the icon set (`codes` of the day, of the JSON, else the page's `feed.codes`) |
| `condition`, `title` | text | the condition in words; a title of its own |
| `extras` | up to 6 `{"icon", "value", "label", "color"}` | the cards; `value` a text or a number |
| `now.temp` | number | the temperature now: home's when `weather_feed` names the item and `outdoor_temperature` is not set |

The page shows a day when the item changes and when a day begins; an item
not set yet shows "–", a text that is no such JSON shows as it is, one of more
than 6 KB as "List too long". The home screen takes today's icon, high and low from the same
item with `"weather_feed": {"item": "Weather_Days", "codes": "bom"}`.

A rule for the Bureau of Meteorology's forecast (JavaScript Scripting), after ubeaut: it fetches the daily
forecast straight from BOM's API every two hours (poll it no more often) and writes `Weather_Days`. BOM switched
to a new API in December 2026 (the old `api.weather.bom.gov.au` answers 403): the place is now a forecast grid
cell. Look yours up by name, e.g.
`https://api.bom.gov.au/apikey/v1/locations/places/autocomplete?name=Brisbane&limit=5` gives
`"gridcells": {"forecast": {"x": 689, "y": 351}}` and the place's `"timezone"`. The new API gives the condition
as a number (`icon_code`), which the rule turns into the words of the `bom` code set, and no text and no
temperature now. BOM gives each day as its local midnight in UTC (`2026-12-10T14:00:00Z` is 11 December in
Brisbane): the date is read in the place's zone, else every day shows a day early. BOM blocks requests with the
name openHAB's HTTP client sends by itself (a page "Your access is blocked"), so the rule sends a `User-Agent` of
its own.

```javascript
const x = 689, y = 351;                    // your place's forecast grid cell (see above)
const zone = 'Australia/Brisbane';         // its time zone
const target = 'Weather_Days';             // the item the panel reads
const headers = {'User-Agent': 'OHpanel', 'Accept': 'application/json'};   // without them BOM blocks the request

// BOM's icon_code -> the bom code set (BOM's ADFD user guide, table 27 "Weather icons")
const ICONS = {1: 'sunny', 2: 'clear', 3: 'partly_cloudy', 4: 'cloudy', 6: 'hazy', 8: 'light_rain', 9: 'windy',
               10: 'fog', 11: 'shower', 12: 'rain', 13: 'dusty', 14: 'frost', 15: 'snow', 16: 'storm',
               17: 'light_shower', 18: 'heavy_shower', 19: 'cyclone'};

rules.JSRule({
  name: 'OHpanel weather from BOM',
  triggers: [triggers.GenericCronTrigger('0 5 */2 * * ?'), triggers.SystemStartlevelTrigger(100)],
  execute: () => {
    const text = actions.HTTP.sendHttpGetRequest('https://api.bom.gov.au/apikey/v1/forecasts/daily/' + x + '/' + y
                                                 + '?timezone=' + zone, headers, 30000);
    let bom;
    try {
      bom = JSON.parse(text);
    } catch (e) {
      items[target].postUpdate('BOM data not readable');
      return;
    }
    const days = ((bom.fcst && bom.fcst.daily) || []).slice(0, 7).map(d => {
      // BOM's date is the local midnight in UTC: the day it is in the place's zone
      const date = time.toZDT(d.date_utc).withZoneSameInstant(time.ZoneId.of(zone)).toLocalDate().toString();
      const a = (d.atm && d.atm.surf_air) || {};
      const day = {date, icon: ICONS[a.weather && a.weather.icon_code] || 'none'};
      if (a.temp_max_cel != null) day.max = Math.round(a.temp_max_cel);
      if (a.temp_min_cel != null) day.min = Math.round(a.temp_min_cel);
      day.extras = [];
      const p = a.precip || {};
      if (p.any_probability_percent != null)
        day.extras.push({icon: 'weather-rainy', value: Math.round(p.any_probability_percent) + ' %', label: 'Rain'});
      if (p.exceeding_25percentchance_total_mm)   // BOM's "possible rainfall": 50 % to 25 % chance
        day.extras.push({icon: 'water', label: 'Amount',
                         value: (p.exceeding_50percentchance_total_mm || 0) + '–' + p.exceeding_25percentchance_total_mm + ' mm'});
      if (a.radiation && a.radiation.uv_clear_sky_max_code != null)
        day.extras.push({icon: 'weather-sunny-alert', value: String(Math.round(a.radiation.uv_clear_sky_max_code)), label: 'UV'});
      return day;
    });
    items[target].postUpdate(JSON.stringify({codes: 'bom', days}));
  }
});
```

A rule for the Open-Meteo binding's daily time series (the binding's default):
the coming days of its items (linked to the `forecastDaily` channels) are kept
only by a persistence service that stores the future – install one such as
In-Memory or InfluxDB and give the items the `forecast` strategy; rrd4j stores
no future. (The binding's `dailySplit` gives an item per day instead:
those go into `days` as they are, without a rule.)

```javascript
const SERVICE = 'inmemory';   // the persistence service with the forecast
const DAYS = 7;

function byDay(item, from, to) {   // the item's values from today on, by local day ("2026-11-13" -> value)
  const out = {};
  for (const p of items[item].persistence.getAllStatesBetween(from, to, SERVICE))
    out[p.timestamp.toLocalDate().toString()] = p.numericState;
  return out;
}

rules.JSRule({
  name: 'OHpanel weather from Open-Meteo',
  triggers: [triggers.GenericCronTrigger('0 5 * * * ?'), triggers.SystemStartlevelTrigger(100)],
  execute: () => {
    const from = time.toZDT().withHour(0).withMinute(0).withSecond(0).withNano(0);
    const to = from.plusDays(DAYS);
    const max = byDay('OM_TempMax', from, to), min = byDay('OM_TempMin', from, to);
    const code = byDay('OM_WeatherCode', from, to), rain = byDay('OM_RainChance', from, to);
    const days = [];
    for (let k = 0; k < DAYS; k++) {
      const date = from.plusDays(k).toLocalDate().toString();
      if (max[date] === undefined && code[date] === undefined)
        continue;
      const day = {date, max: max[date], min: min[date], icon: code[date]};
      if (rain[date] !== undefined)
        day.extras = [{icon: 'weather-rainy', value: Math.round(rain[date]) + ' %', label: 'Rain'}];
      days.push(day);
    }
    items.Weather_Days.postUpdate(JSON.stringify({codes: 'wmo', days}));
  }
});
```

### `qr`

| NSPanel | Pro Gen2 | Pro 1st gen (120) |
|:---:|:---:|:---:|
| <img src="images/screens/display-qr.png" alt="NSPanel" height="170"> | <img src="images/screens/pro-gen2/qr.jpg" alt="NSPanel Pro Gen2" height="170"> | <img src="images/screens/pro-120/qr.jpg" alt="NSPanel Pro 120" height="170"> |

The smallest one:

```json
{"id": "guests", "type": "qr", "title": "Guest WiFi", "text": "WIFI:T:WPA;S:Guests;P:welcome-home;;"}
```

A QR code on a white card, drawn by the panel itself, with a caption of up to two lines under it.

| Key | Value | |
|---|---|---|
| `text` | up to 200 characters | what the code holds: a link, a text, or a Wi-Fi login (`WIFI:T:WPA;S:guest;P:secret;;`; the web interface writes it from the network's name and password) |
| `caption` | text, or a list of 2 texts | under the code, one line or two, e.g. `["Wi-Fi: {ssid}", "Password: {password}"]`; `{ssid}` and `{password}` show the network and password of a Wi-Fi login |
| `color` | a colour (see above) | the code's colour (default: the theme's accent); a light one is darkened, so that a phone reads the code |
| `style` | `solid` (default), `dots` | `dots`: the modules apart (the three corner squares stay whole) |
| `ecc` | `low`, `medium` (default), `quartile`, `high` | error correction: higher survives more damage, with smaller modules |

```json
{"id": "guests", "type": "qr", "title": "Guest Wi-Fi", "caption": ["Wi-Fi: {ssid}", "Password: {password}"],
 "text": "WIFI:T:WPA;S:guest;P:secret;;", "style": "dots"}
```

### `image`

The smallest one:

```json
{"id": "door", "type": "image", "title": "Front door", "item": "Door_Camera_Image"}
```

One picture under the title, as large as the page has room for, its shape kept: a camera's snapshot, a picture
openHAB holds. The NSPanel Pro shows it at its screen's own resolution. The NSPanel fetches it and draws it itself, in points of 3 x 3 pixels (the display takes no picture at
runtime: a photo is a few thousand rectangles, a few seconds to draw; it appears as `display.cover_reveal` says,
as the media page's cover, a picture fetched again over the last one too).

| Key | Panel | Value | |
|---|---|---|---|
| `item` | all | item | an **Image** item (the panel fetches its picture from openHAB when the page shows it, and again when it changes), or a String item holding an address (`http(s)://...`, a path on the openHAB server `/static/...`, `data:image/...`) |
| `url` | all | address | instead of `item`: a fixed address, `http(s)://...` or a path on the openHAB server (`/static/cam.jpg`) |
| `refresh` | all | seconds, 0 ... 86400 | while the page shows, the picture is fetched again this long after the last one was drawn; default: 10 with `url`, 0 (only when the item changes) with `item` |
| `pixel` | NSPanel | 2 ... 6 | how large a point is drawn (default 3): 2 is finer and takes about twice as long, 4 coarser and faster |
| `icon` | all | icon | for the page list and shortcuts |

The NSPanel reads JPEG (baseline and progressive) and PNG, decoded as they download: the file's size does not count (an Image item's picture, which comes as text: up to 400 KB), a progressive JPEG up to about 2 megapixels, a PNG of 8192 x 8192 at most -- a large one takes long, a 2400 x 1600 PNG some 45 s (a PNG's transparent parts show dark grey). Smaller is faster: its display shows at most
about 140 x 80 points anyway, so ask the camera for a small picture; for the NSPanel Pro one about as large as its
screen. Frigate:
`http://frigate:5000/api/<camera>/latest.jpg?h=320`. An address the panel cannot reach, or a picture it cannot
read: the page stays empty (the NSPanel Pro keeps the last picture), the log says why (Diagnostics).

```json
{"id": "driveway", "type": "image", "title": "Driveway", "url": "http://frigate:5000/api/driveway/latest.jpg?h=320",
 "refresh": 5}
```

A picture a rule writes into an Image item (a doorbell's snapshot) shows when the item changes:
`{"id": "door", "type": "image", "title": "Front door", "item": "Doorbell_Snapshot"}`. A picture
too large for the panel to take from openHAB's event stream it fetches from openHAB's REST API, with its token.

### `video`

*Panels: NSPanel Pro*

The smallest one:

```json
{"id": "door", "type": "video", "title": "Front door", "url": "rtsp://go2rtc:8554/door"}
```

A camera's stream or a clip under the title. It plays as the page opens and stops as it is left (the
camera's connection is let go) or the screen goes dark; a clip then goes on where it was. The ESP32 takes the page in its
configuration and leaves it out: it is not in the swipe row there, and what opens it does nothing.

| Key | Value | |
|---|---|---|
| `item` | item | a String item holding the address: a rule chooses what plays |
| `url` | address | instead of `item`: `rtsp://...`, `rtsps://...`, `http(s)://...` or a path on the openHAB server (`/static/clip.mp4`) |
| `user`, `password` | text | the camera's login, as it is; instead, it can be in the address (`rtsp://user:password@camera/stream`, special characters written as `%40`), which then counts. Over http(s) as the camera asks for it, Basic or Digest. The password is stored in the panel configuration; a backup holds it only with the passwords |
| `fit` | `whole`, `fill` | the whole picture (default), or the room filled, the picture's edges cut |
| `sound` | true / false | with its sound from the start (default false: a touch on the loudspeaker switches it on until the page closes) |
| `volume` | 1 ... 100 | how loud it starts, in % of the panel's own volume (default 40; 100: as loud as the panel can). The slider over the loudspeaker changes it until the page closes |
| `repeat` | true / false | a clip starts over at its end (default false) |
| `keep_on` | true / false | the screen stays bright and the page open while it plays, instead of `home_after` and the screen's dimming (default false). A clip that ends does so anyway |
| `tls_verify` | true / false | false: the certificate of a camera (`https://`, `rtsps://`) is not checked, for one it made itself (default true). The connection is encrypted still, but whoever is in between could pose as the camera and read its password. A video from openHAB goes by openHAB's own setting (Settings > openHAB) |
| `icon` | icon | for the page list and shortcuts |

What it plays: **RTSP** (over TCP, H.264; H.265 did not show a picture on every panel, set the camera to H.264 then; `rtsps://` encrypted, port 322 where none is named, without SRTP: UniFi Protect's address
without its `?enableSrtp`), **HLS** (`.m3u8`), **MJPEG** (`multipart/x-mixed-replace`), and **files** over
http(s) (mp4, webm, mkv, ts). What an address is, its ending or the server's answer tells. The log leaves the login out. A camera's smaller
stream (up to about 1280 x 720) is enough for the panel and starts sooner. WebRTC is not among them: go2rtc and Frigate offer
the same camera as RTSP (`rtsp://<host>:8554/<camera>`).

A touch shows the controls for a few seconds: the whole screen, the sound and its volume where there is one, pause and play, and a clip's place. A stream paused lets go of its connection and keeps its last picture; play shows what is live then, as does coming back to the page or the screen coming on again.
A camera that describes its stream badly (its picture's parameter sets left out, a second format named that it does not send,
its AAC sound packed twice, as Bosch cameras do) is played all the same; the log names what it offers. A sound the panel cannot
read is left out.

A stream that breaks off or cannot be reached is taken up again by itself, first after 2 seconds, then up to every 30; the log
says why (Diagnostics).

```json
{"id": "door", "type": "video", "title": "Front door", "icon": "cctv", "url": "rtsp://go2rtc:8554/door", "keep_on": true}
```

With `display.open_page` a rule opens the page as the doorbell rings.

### `spotify`

*Panels: NSPanel Pro*

| Pro Gen2 | Pro 1st gen (120) |
|:---:|:---:|
| <img src="images/screens/pro-gen2/spotify.jpg" alt="The player on the NSPanel Pro Gen2" height="200"> | <img src="images/screens/pro-120/spotify.jpg" alt="The player on the NSPanel Pro 120" height="200"> |
| <img src="images/screens/pro-gen2/spotify-lists.jpg" alt="The playlists on the NSPanel Pro Gen2" height="200"> | <img src="images/screens/pro-120/spotify-lists.jpg" alt="The playlists on the NSPanel Pro 120" height="200"> |
| <img src="images/screens/pro-gen2/spotify-titles.jpg" alt="A playlist's titles on the NSPanel Pro Gen2" height="200"> | <img src="images/screens/pro-120/spotify-titles.jpg" alt="A playlist's titles on the NSPanel Pro 120" height="200"> |
| <img src="images/screens/pro-gen2/spotify-search.jpg" alt="The search on the NSPanel Pro Gen2" height="200"> | <img src="images/screens/pro-120/spotify-search.jpg" alt="The search on the NSPanel Pro 120" height="200"> |

The smallest one (the account is still to be chosen):

```json
{"id": "music", "type": "spotify", "title": "Spotify"}
```

With its account and the speaker it begins with:

```json
{"id": "music", "type": "spotify", "title": "Spotify", "icon": "spotify", "account": "<the account's ID>", "speaker": "Living room"}
```

A player of its own for Spotify, with the playlists and albums of an account. It plays on Sonos speakers and Spotify Connect
devices without openHAB; the [media](#media) pages stay with openHAB.

| Key | Value | |
|---|---|---|
| `account` | text | the account the page shows, by its ID (the editor offers the accounts by name). Without it the page shows no music, only that an account has to be set |
| `speaker` | text | what the page plays on until a speaker is chosen on it: a Sonos room or a Spotify Connect device, by name (the editor lists them). Left out, or not there: chosen on the page (the only one there is by itself) |
| `icon` | icon | for the page list and shortcuts |

**Before the first music** the panel needs a Spotify app of your own and a login, once: [Set up Spotify](install-nspanel-pro.md#spotify).
The accounts belong to the panel, not to this configuration. Each page has one: make a page for each of the family.

**The page**

- **The player:** cover, title and artist, previous, play/pause and next, the volume. The speaker's name at the top opens the list
  of speakers. The key at the bottom left opens what comes next; a touch on a title there goes on with it.
- **"Choose music"** leads to three tabs:
  - *Recent*: the playlists and albums played in the last seven days (none: in the seven days up to the last one played).
  - *Playlists*: the liked songs, the account's own playlists and those made by Spotify. Playlists of others that it follows are left
    out; any can be added by its link.
  - *Albums*: the saved ones.
- **A touch on a playlist or album** opens its titles. It plays from the first, shuffled, or from the title touched.
- **The magnifier** searches all of Spotify with a keyboard on the screen. A song found plays, and its album goes on after it; an
  album or a playlist opens.
- **What plays** stays as a bar under the playlists and albums: pause it there, or touch it to return to the player.
- **The cross** closes what is open on top (the list of speakers, the volume, a list's titles, the search), then the page.
- The page opens with the player where something plays, else with the lists. While its speaker plays it stays open (no
  `home_after`).

**What it plays on**

| | Sonos speakers | Spotify Connect devices |
|---|---|---|
| Which | those in the panel's network, found by themselves; one in another network by its address | those logged in to Spotify with the page's account just then: a computer, a phone, a television, a speaker |
| Plays with | the Spotify account set up in the Sonos app, whichever account chose the music | the page's account, which needs Premium and plays on one device at a time |
| Several together | + in the list of speakers takes a room along, - lets it go; the volume is then the group's, the differences between the rooms kept | – |
| Liked songs | the first 500 | the first 100 |
| Volume | always | where the device lets it be set (many a phone does not) |

Choosing another speaker changes which one the page shows and controls; the music stays where it plays. If something plays on the one
left, the page asks whether to pause it. Each page remembers its speaker.

**Good to know**

- Starting something on a Sonos speaker replaces its queue.
- Spotify does not list the playlists it makes itself (Discover Weekly, Made for you) to other apps. Each is on the page a few minutes after it was
  played, or at once when added by its link. Of some, Spotify does not tell the titles either: those start as a whole.
- Another account's private playlists and the liked songs go to Sonos title by title, the first ones before it sounds, the rest
  while it plays.
- *Recent* does not know what the account of the Sonos app played there, apart from what was started on the panel.
- What comes next is all of a Sonos queue, what was played above it; of a Connect device, and of a Sonos speaker that Spotify's app plays on, about 20 titles.
- Podcasts are not shown.
- Spotify ends every login after 180 days. From two weeks before, the page shows a QR code that opens the settings on a phone.

It opens from a tile, a shortcut or a hardware button and cannot be in the swipe row.

**On the NSPanel (ESP32)** the page may stay in the configuration, so that both kinds of panel can share one: it is taken and kept, but not
shown, and what opens it does nothing. Firmware up to 0.29.1 does not know the type and refuses a configuration
with it.

### `system`

<img src="images/screens/display-info.png" alt="system" width="360">

The smallest one:

```json
{"id": "info", "type": "system"}
```

The info page is built in, like the settings page: always there with the id
`info`, never deleted; a page `{"id": "info", "type": "system", "title"}` in
the configuration only gives it another title (default "Panel info" /
"Panel-Info"). Reach it from a tile, a shortcut or the swipe row. Eight cards, refreshed every second while it is shown:
an icon, a small label and the value each (a value too long for its line in
two smaller lines): the firmware, the display design (or that it is
outdated), the uptime, the free memory, the PSRAM, the WiFi network (its
signal as a small icon), the IP address and openHAB's host (protocol and port
with the label). The labels follow the language.

With an IPv6 address the IP card shows the IPv4 address above it and the IPv6
address below (shortened in the middle when it does not fit; on an IPv6-only
network the IPv6 address alone). Tapping the IP card opens the network page
over the info page: the IPv4 address with its prefix, the gateway, the IPv6
addresses (global, unique local, link-local), the IPv6 router on a network
without IPv4, the DNS servers in the order the panel asks them, the time
server and the panel's .local name. The back arrow in its title, or the close
cross, goes back to the info page.

### The settings page

Built in: always there with the id `settings`, never configured (no page may
use that id); reach it from a button or a shortcut's `open` (it cannot
be in the swipe row). The screen's settings on the panel itself: sliders for the brightness in use
and when idle and for the time until idle (`display.screen`), and a restart
button that asks for a second tap. What is set there is kept like a change in
the web interface, and sent to a linked item. Its title is "Settings" /
"Einstellungen".
