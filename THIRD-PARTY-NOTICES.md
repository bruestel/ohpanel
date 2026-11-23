# Third-party notices

This project is licensed under the Apache License 2.0; see [LICENSE](LICENSE).

The **firmware images** are not only this source. Building links in the ESP-IDF
framework and the components listed below, so a released `.bin` carries other
people's code, under their licences. This file records what and whose.

One component is vendored into the repository: Nayuki's QR code generator, in
`components/qrcodegen` with its licence. The others are fetched at build time by
the IDF component manager, pinned by `dependencies.lock`, and the framework comes
from the PlatformIO platform pinned in `platformio.ini`.

## What the images contain

| Component | Version | Licence | Source |
| :--- | :--- | :--- | :--- |
| ESP-IDF | 6.0.1 | Apache-2.0 | [espressif/esp-idf](https://github.com/espressif/esp-idf) |
| FreeRTOS kernel | 10.5.1 | MIT | bundled with ESP-IDF |
| lwIP | 2.2.0 | BSD-3-Clause | bundled with ESP-IDF |
| Mbed TLS | 4.0.0 | Apache-2.0 | bundled with ESP-IDF |
| Wi-Fi and PHY libraries | with ESP-IDF 6.0.1 | Apache-2.0 (see below) | [espressif/esp32-wifi-lib](https://github.com/espressif/esp32-wifi-lib) |
| cJSON | 1.7.19~2 | MIT | [espressif/cjson](https://components.espressif.com/components/espressif/cjson) |
| mDNS | 1.14.0 | Apache-2.0 | [espressif/mdns](https://components.espressif.com/components/espressif/mdns) |
| QR Code generator library (C), Copyright Project Nayuki | vendored (`components/qrcodegen`) | MIT (`components/qrcodegen/LICENSE`) | [nayuki/QR-Code-generator](https://github.com/nayuki/QR-Code-generator) |

**Mbed TLS** is offered under Apache-2.0 *or* GPL-2.0-or-later; the Apache-2.0
option applies here.

**The Wi-Fi and PHY libraries** are shipped by Espressif as pre-compiled
binaries under Apache-2.0. Their source is not published, so they cannot be
rebuilt from source the way everything else here can.

## Tooling

`boards/nspanel/nextion/tools/nhw/` contains two modules of
[newmatik/nextion-hmi-writer](https://github.com/newmatik/nextion-hmi-writer)
(MIT, Copyright 2026 Newmatik GmbH, licence in that directory). They are build
tools for the display design and not part of the firmware.

## Display firmware

The display image (`build/ohpanel-nspanel-<variant>-display-<version>.tft`, built by
`boards/nspanel/nextion/build.sh`) is compiled by the Nextion Editor and contains, besides this project's pages
and pictures:

| Part | Licence | Source |
| :--- | :--- | :--- |
| Nextion display runtime (operating code of the display, added by the Nextion Editor 1.68.1 when compiling) | proprietary, ITEAD Studio | [Nextion Editor](https://nextion.tech/nextion-editor/) |
| Fonts 16 .. 72 px, named "Ubuntu derivative OHpanel" as the licence asks of a converted font, rendered from Ubuntu Regular 0.83, Copyright 2011 Canonical Ltd. (`boards/nspanel/nextion/assets/fonts/Ubuntu-R.ttf`) | Ubuntu Font Licence 1.0 (`boards/nspanel/nextion/assets/fonts/UFL.txt`) | [Ubuntu font](https://design.ubuntu.com/font) |
| Icon fonts `icons24` and `icons32`: Material Design Icons, and Latin-1 from Noto Sans Regular 2.015, Copyright 2022 The Noto Project Authors (`boards/nspanel/nextion/assets/fonts/NotoSans-Regular.ttf`) | Apache 2.0 (Material Design Icons), SIL Open Font License 1.1 (Noto Sans, `boards/nspanel/nextion/assets/fonts/OFL.txt`) | [Material Design Icons](https://pictogrammers.com/library/mdi/), [Noto](https://github.com/notofonts/latin-greek-cyrillic) |
| Weather icons: Meteocons by Bas Milius, "fill" style of release 2.0.0 (the static SVGs), rendered per background (`boards/nspanel/nextion/assets/meteocons`); its "line" style of the same release, recoloured darker, for the White background (`boards/nspanel/nextion/assets/meteocons-line`) | MIT (`boards/nspanel/nextion/assets/meteocons/LICENSE`, `boards/nspanel/nextion/assets/meteocons-line/LICENSE`) | [basmilius/weather-icons](https://github.com/basmilius/weather-icons) |
| Own pictures: backgrounds, button tiles, badges and their variants per background (`boards/nspanel/nextion/assets`) | Apache 2.0 (this project) | |

The fonts are made
by `boards/nspanel/nextion/fonts.py` from the TrueType fonts in `boards/nspanel/nextion/assets/fonts` and
compiled into the display image as bitmaps.

## Display design

The display design is this project's own: built by
`boards/nspanel/nextion/ohpanel_hmi.py` on an empty project of the Nextion Editor
(`boards/nspanel/nextion/seed`, made by `boards/nspanel/nextion/tools/make-seed.sh`), with
the pictures of `boards/nspanel/nextion/assets`. Its pages were inspired by
[Blackymas/NSPanel_HA_Blueprint](https://github.com/Blackymas/NSPanel_HA_Blueprint).

## Icons

[Material Design Icons](https://pictogrammers.com/library/mdi/) by
Pictogrammers (Austin Andrews and contributors), Apache License 2.0:

- the web interface embeds the paths of its menu icons (`www/index.html`; the
  openHAB entry's is the openHAB logo, see `ohpanel-openhab` below);
- the panel's icon set (embedded in the firmware by
  `tools/gen_display_assets.py`) carries the table of icon names and code
  points (`boards/nspanel/nextion/icons.json`) and a 24 px picture of every icon, drawn from
  the MDI font in `boards/nspanel/nextion/assets/fonts/materialdesignicons-webfont.ttf`
  (Apache License 2.0, `boards/nspanel/nextion/assets/fonts/MDI-LICENSE.txt`), and the
  icons' categories and aliases (`boards/nspanel/nextion/icon-meta.json`, from MDI's
  `meta.json`); the web interface draws its icons from it;
- the display design's icon fonts are drawn from the same MDI font
  (`boards/nspanel/nextion/fonts.py`).

## OHpanel's own icons

The icons named `ohpanel-...` (`boards/nspanel/nextion/own_icons.py`, `boards/nspanel/nextion/assets/icons/`)
are this project's, under its Apache License 2.0, with two exceptions:

- `ohpanel-speaker-wave-1` .. `-3` are MDI's `volume-high`
  (Material Design Icons, Apache License 2.0), split into its speaker and
  waves;
- `ohpanel-openhab` is the openHAB logo (from
  [openhab-docs](https://github.com/openhab/openhab-docs), `openhab-logo-square.svg`),
  in one colour so the display can draw it as an icon. "openHAB" and the
  openHAB logo are trademarks of the openHAB Foundation e.V.; the icon only
  refers to openHAB, the software the panel works with. OHpanel is not
  affiliated with or endorsed by the openHAB Foundation (see below).

## The demo and the flasher (GitHub Pages)

The demo (`tools/build_demo.py`) serves the web interface and the firmware's icon set (Material Design Icons,
Apache License 2.0, see above) with invented data; the flasher serves the factory image of the latest release.
Both publish the licences of what they serve under `licences/`. The flasher loads
[ESP Web Tools](https://github.com/esphome/esp-web-tools) (Apache License 2.0) from unpkg.com in the browser;
it is not part of this repository or of any image.

## Logo typeface

The wordmark of the logo (`logo/`) is set in
[Sora](https://github.com/sora-xor/sora-font), Copyright 2019 The Sora Project
Authors, under the SIL Open Font License 1.1. The font file and the licence are
in `boards/nspanel/nextion/assets/fonts/`; the build renders it into pictures and outlines, so
no firmware image contains the font itself.

## Name and colours

OHpanel is a community project and is not affiliated with or endorsed by the
openHAB project or the openHAB Foundation. "openHAB" is a trademark of the
openHAB Foundation e.V. The logo borrows only openHAB's brand colour; its
shapes are our own.

## NSPanel Pro app

The Android app for the NSPanel Pro (`nspanel-pro-gen2/android`) is OHpanel's own code under the Apache License 2.0.
Its APK carries, besides it, the libraries Gradle fetches (pinned in `nspanel-pro-gen2/android/gradle/libs.versions.toml`),
the web interface's (pinned in `nspanel-pro-gen2/android/web/package-lock.json`) and these assets; the licence texts
the APK carries are in its `assets/licenses` (`nspanel-pro-gen2/android/app/src/main/assets/licenses`) and
`assets/design/licenses`.

| What | Licence | Source |
|---|---|---|
| Jetpack Compose, AndroidX, Kotlin and kotlinx (the app's screen and runtime) | Apache 2.0 | [developer.android.com/jetpack](https://developer.android.com/jetpack), [kotlinlang.org](https://kotlinlang.org) |
| Ktor and Netty (the web server) | Apache 2.0 | [ktor.io](https://ktor.io), [netty.io](https://netty.io) |
| Bouncy Castle (the certificates) | Bouncy Castle Licence (MIT) | [bouncycastle.org](https://www.bouncycastle.org) |
| jmDNS (the panel's .local name, finding openHAB) | Apache 2.0 | [jmdns/jmdns](https://github.com/jmdns/jmdns) |
| Eclipse Paho MQTT v5 client (the eWeLink app's broker) | EPL 2.0 / EDL 1.0 | [eclipse/paho.mqtt.java](https://github.com/eclipse/paho.mqtt.java) |
| OkHttp (openHAB, pictures) | Apache 2.0 | [square/okhttp](https://github.com/square/okhttp) |
| json-schema-validator by OptimumCode (the panel configuration's check) | MIT | [OptimumCode/json-schema-validator](https://github.com/OptimumCode/json-schema-validator) |
| LiteRT (the wake word's models) | Apache 2.0 | [google-ai-edge/LiteRT](https://github.com/google-ai-edge/LiteRT) |
| ZXing core (the QR page's codes) | Apache 2.0 | [zxing/zxing](https://github.com/zxing/zxing) |
| Lottie for Android (the weather icons drawn and animated) | Apache 2.0 | [airbnb/lottie-android](https://github.com/airbnb/lottie-android) |
| Vue and Vue Router (the web interface) | MIT | [vuejs/core](https://github.com/vuejs/core), [vuejs/router](https://github.com/vuejs/router) |
| The wake word's models and their training data, see `assets/licenses/WAKE-WORD.txt` and `assets/licenses/hey_openhab` | Apache 2.0 (models); the data's licences there | [esphome/micro-wake-word-models](https://github.com/esphome/micro-wake-word-models), [kahrendt/microWakeWord](https://github.com/kahrendt/microWakeWord) |
| Silero VAD v5's weights (the end of what is said) | MIT (`assets/licenses/SILERO-VAD.txt`) | [snakers4/silero-vad](https://github.com/snakers4/silero-vad) |
| KISS FFT's approach in the wake word's feature frontend | BSD 3-Clause (`assets/licenses/KISSFFT-BSD-3-Clause.txt`) | [mborgerding/kissfft](https://github.com/mborgerding/kissfft) |
| The display design's fonts, taken as they are for the panel's own screen: Ubuntu Regular 0.83 (Canonical Ltd.) and the Material Design Icons webfont | Ubuntu Font Licence 1.0 (`assets/licenses/UFL.txt`); Apache 2.0 (`assets/design/licenses/MDI-LICENSE.txt`) | [Ubuntu font](https://design.ubuntu.com/font), [Material Design Icons](https://pictogrammers.com/library/mdi/) |
| The weather pictures of the display design (Meteocons 2.0.0, see *Display design* above), for the White background and an icon without an animation | MIT (`assets/design/licenses/METEOCONS-LICENSE.txt`) | [basmilius/weather-icons](https://github.com/basmilius/weather-icons) |
| Weather icons: Meteocons by Bas Milius, the Lottie animations of `@meteocons/lottie` 0.1.0, style "fill" (the icons the weather code tables use; `assets/design/weather-lottie`) | MIT (`assets/licenses/meteocons-lottie/LICENSE`) | [basmilius/meteocons](https://github.com/basmilius/meteocons) |

The backgrounds (`nspanel-pro-gen2/tools/backgrounds.py`) and OHpanel's own icons (`nspanel-pro-gen2/tools/own_icons.py`)
are drawn by the display design's own code (see *Display design* and *OHpanel's own icons*): OHpanel's, Apache 2.0.
