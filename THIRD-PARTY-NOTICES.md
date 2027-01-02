# Third-party notices

OHpanel is licensed under the Apache License 2.0; see [LICENSE](LICENSE). What it ships contains other people's work
too, under their licences. This file says what, whose and in which part.

| Part | What is in it |
| :--- | :--- |
| [General](#general) | the name, the logo, openHAB's trademark |
| [Shared by both](#shared-by-both) | the fonts, icons and weather icons of the NSPanel and the NSPanel Pro |
| [ESP32](#esp32) | the firmware, its web interface, the display firmware (`.tft`) |
| [Android](#android) | the app for the NSPanel Pro (`.apk`), its web interface, the wake word |
| [Website](#website) | the demo and the browser flasher |
| [Build tools](#build-tools) | in the repository, but in nothing that is shipped |

The licence texts: in the release's zips under `licences/`, in the APK under `assets/licenses`,
`assets/design/licenses` and `META-INF`, on the website under `licences/`.

## General

### Name and trademarks

OHpanel is a community project and is not affiliated with or endorsed by the openHAB project or the openHAB
Foundation. "openHAB" and the openHAB logo are trademarks of the openHAB Foundation e.V.; they are used only to refer
to openHAB, the software the panel works with.

### Logo

The logo (`logo/`) borrows only openHAB's brand colour; its shapes are our own. Its wordmark is set in
[Sora](https://github.com/sora-xor/sora-font), Copyright 2019 The Sora Project Authors, SIL Open Font License 1.1
(`shared/design/fonts/OFL.txt`). It is drawn into pictures and outlines: nothing shipped contains the font itself.

## Shared by both

In `shared/design/`, for the NSPanel's display and the NSPanel Pro's screen.

| What | Licence | Source |
| :--- | :--- | :--- |
| Material Design Icons by Pictogrammers (Austin Andrews and contributors): the font, the icons' names, categories and aliases (`icons.json`, `icon-meta.json`), the menu icons of the web interface | Apache 2.0 (`fonts/MDI-LICENSE.txt`) | [Material Design Icons](https://pictogrammers.com/library/mdi/) |
| Meteocons 2.0.0 by Bas Milius, the weather icons: the "fill" style (`meteocons`), and the "line" style recoloured darker for the White background (`meteocons-line`) | MIT (`meteocons/LICENSE`, `meteocons-line/LICENSE`) | [basmilius/weather-icons](https://github.com/basmilius/weather-icons) |
| Ubuntu Regular 0.83, Copyright 2011 Canonical Ltd., the text font | Ubuntu Font Licence 1.0 (`fonts/UFL.txt`) | [Ubuntu font](https://design.ubuntu.com/font) |

The icon set both web interfaces draw their icons from (`icon_set.py`) has a 24 px picture of every Material Design
Icon, with the names, categories and aliases.

### OHpanel's own icons

The icons named `ohpanel-...` (`own_icons.py`, `icons/`) are this project's, Apache 2.0, with two exceptions:

- `ohpanel-speaker-wave-1` .. `-3` are `volume-high` of the Material Design Icons (Apache 2.0), split into its speaker
  and waves;
- `ohpanel-openhab` is the openHAB logo (`openhab-logo-square.svg` from
  [openhab-docs](https://github.com/openhab/openhab-docs)) in one colour, so the display can draw it as an icon; a
  trademark, see [Name and trademarks](#name-and-trademarks).

## ESP32

### Firmware

The images (`.bin`) contain, besides OHpanel's code and the icon set above, the ESP-IDF framework (from the PlatformIO
platform pinned in `esp32/platformio.ini`) and components the IDF component manager fetches (pinned in
`esp32/dependencies.lock`). The QR code generator is in the repository.

| Component | Version | Licence | Source |
| :--- | :--- | :--- | :--- |
| ESP-IDF | 6.0.1 | Apache 2.0 | [espressif/esp-idf](https://github.com/espressif/esp-idf) |
| FreeRTOS kernel | 10.5.1 | MIT | bundled with ESP-IDF |
| lwIP | 2.2.0 | BSD 3-Clause | bundled with ESP-IDF |
| Mbed TLS | 4.0.0 | Apache 2.0 (chosen; or GPL 2.0 or later) | bundled with ESP-IDF |
| Wi-Fi and PHY libraries, pre-compiled by Espressif, their source not published | with ESP-IDF 6.0.1 | Apache 2.0 | [espressif/esp32-wifi-lib](https://github.com/espressif/esp32-wifi-lib) |
| cJSON | 1.7.19~2 | MIT | [espressif/cjson](https://components.espressif.com/components/espressif/cjson) |
| lowzag (progressive JPEGs), Copyright 2026 Tom (defensiblelogic.com) | 2.2.1 | MIT | [lowzag/lowzag](https://github.com/lowzag/lowzag) |
| mDNS | 1.14.0 | Apache 2.0 | [espressif/mdns](https://components.espressif.com/components/espressif/mdns) |
| QR Code generator library (C), Copyright Project Nayuki | in `esp32/components/qrcodegen` | MIT (`LICENSE` there) | [nayuki/QR-Code-generator](https://github.com/nayuki/QR-Code-generator) |

Only in the ESP32-S3-4848S040's (pinned in `esp32/dependencies-s3.lock`):

| Component | Version | Licence | Source |
| :--- | :--- | :--- | :--- |
| LVGL, Copyright 2021 LVGL Kft | 9.2.2 | MIT | [lvgl/lvgl](https://github.com/lvgl/lvgl) |
| esp_lvgl_port | 2.9.3 | Apache 2.0 | [espressif/esp_lvgl_port](https://components.espressif.com/components/espressif/esp_lvgl_port) |
| ThorVG, Copyright the ThorVG project, with RapidJSON, Copyright 2015 THL A29 Limited, a Tencent company, and Milo Yip | 0.13.5, bundled with LVGL | MIT (`esp32/components/app_display_s3/THORVG-LICENSE.txt`) | [thorvg/thorvg](https://github.com/thorvg/thorvg) |
| Meteocons' Lottie animations, the moving weather icons | see [Weather animations](#weather-animations) | MIT | [basmilius/meteocons](https://github.com/basmilius/meteocons) |

### Web interface

`esp32/www/index.html`, embedded in the firmware, is OHpanel's own and loads nothing from elsewhere. In it from others:
the paths of its menu icons (Material Design Icons, and the openHAB logo, see above), and the LZMA decoder written after
Igor Pavlov's `LzmaSpec.cpp` (public domain, [LZMA SDK](https://www.7-zip.org/sdk.html)).

### Display firmware

The display image (`ohpanel-nspanel-<variant>-display-<version>.tft`) is compiled by the Nextion Editor
(`esp32/boards/nspanel/nextion/build.sh`). Besides OHpanel's pages and pictures it contains the weather icons above,
rendered per background, and:

| What | Licence | Source |
| :--- | :--- | :--- |
| Nextion display runtime (the display's operating code, added by the Nextion Editor 1.68.1) | proprietary, ITEAD Studio | [Nextion Editor](https://nextion.tech/nextion-editor/) |
| Text fonts 16 .. 72 px, rendered from Ubuntu Regular as bitmaps; named "Ubuntu derivative OHpanel", as the licence asks of a converted font | Ubuntu Font Licence 1.0 (`shared/design/fonts/UFL.txt`) | [Ubuntu font](https://design.ubuntu.com/font) |
| Icon fonts, rendered as bitmaps from the Material Design Icons and, for Latin-1, Noto Sans Regular 2.015, Copyright 2022 The Noto Project Authors | Apache 2.0 (Material Design Icons), SIL Open Font License 1.1 (Noto Sans, `shared/design/fonts/OFL.txt`) | [Material Design Icons](https://pictogrammers.com/library/mdi/), [Noto](https://github.com/notofonts/latin-greek-cyrillic) |

The design is this project's own, built as code on an empty project of the Nextion Editor. Its pages were inspired by
[Blackymas/NSPanel_HA_Blueprint](https://github.com/Blackymas/NSPanel_HA_Blueprint).

## Android

The app (`android/`) for the NSPanel Pro. Its APK contains, besides OHpanel's code and what follows, the fonts (Ubuntu,
Material Design Icons), the weather icons and the icon set above. The backgrounds and OHpanel's own icons are drawn by
OHpanel's code.

### Libraries

Fetched by Gradle, their versions pinned in `android/gradle/libs.versions.toml`. The licence texts they do not
bring along themselves are in `assets/licenses/LIBRARIES.txt`, the web interface's too.

| Library | For | Licence | Source |
| :--- | :--- | :--- | :--- |
| Kotlin, kotlinx (coroutines, serialization, datetime, io) | the app | Apache 2.0 | [kotlinlang.org](https://kotlinlang.org) |
| Jetpack Compose, AndroidX | the screen | Apache 2.0 | [developer.android.com/jetpack](https://developer.android.com/jetpack) |
| Lottie for Android | the moving weather icons | Apache 2.0 | [airbnb/lottie-android](https://github.com/airbnb/lottie-android) |
| Media3 ExoPlayer | the video page | Apache 2.0 | [androidx/media](https://github.com/androidx/media) |
| OkHttp, Okio | openHAB, pictures, streams | Apache 2.0; the Public Suffix List in OkHttp: MPL 2.0 | [square/okhttp](https://github.com/square/okhttp), [square/okio](https://github.com/square/okio) |
| okhttp-digest | a camera's login | Apache 2.0 | [rburgst/okhttp-digest](https://github.com/rburgst/okhttp-digest) |
| ZXing core | the QR page | Apache 2.0 | [zxing/zxing](https://github.com/zxing/zxing) |
| Ktor, Netty | the web server | Apache 2.0; parts of Netty under the licences in the APK's `META-INF/license` | [ktor.io](https://ktor.io), [netty.io](https://netty.io) |
| Bouncy Castle | the certificates | Bouncy Castle Licence (MIT) | [bouncycastle.org](https://www.bouncycastle.org) |
| jmDNS | the panel's `.local` name, finding openHAB | Apache 2.0 | [jmdns/jmdns](https://github.com/jmdns/jmdns) |
| Eclipse Paho MQTT v5 client | the eWeLink app's broker | EPL 2.0 or EDL 1.0 | [eclipse/paho.mqtt.java](https://github.com/eclipse/paho.mqtt.java) |
| json-schema-validator | the check of the panel configuration | MIT | [OptimumCode/json-schema-validator](https://github.com/OptimumCode/json-schema-validator) |
| LiteRT (TensorFlow Lite), Copyright The TensorFlow Authors | the wake word's models | Apache 2.0 | [google-ai-edge/LiteRT](https://github.com/google-ai-edge/LiteRT) |

These bring in more, of which the APK has what they use:

- Apache 2.0: [Guava](https://github.com/google/guava), [Typesafe Config](https://github.com/lightbend/config),
  [JSpecify](https://github.com/jspecify/jspecify), [kaml](https://github.com/charleskorn/kaml),
  [snakeyaml-engine-kmp](https://github.com/krzema12/snakeyaml-engine-kmp),
  [urlencoder](https://github.com/ethauvin/urlencoder), [uri-kmp](https://github.com/eygraber/uri-kmp)
- MIT: [SLF4J](https://www.slf4j.org), [karacteristics](https://github.com/OptimumCode/karacteristics),
  [kotlin-codepoints](https://github.com/cketti/kotlin-codepoints),
  [doistx-normalize](https://github.com/Doist/doistx-normalize)
- Apache 2.0 or EPL 1.0: [Jetty ALPN API](https://github.com/jetty-project/jetty-alpn)

### Web interface

Built from `android/web`, its versions pinned in `android/web/package-lock.json`; the panel editor from
`android/panel-editor`, a copy of the ESP32's page (see [its web interface](#web-interface)).

| Library | Licence | Source |
| :--- | :--- | :--- |
| Vue, Vue Router | MIT | [vuejs/core](https://github.com/vuejs/core), [vuejs/router](https://github.com/vuejs/router) |
| lottie-web 5.13.0, its light player (the preview's moving weather icon) | MIT (`assets/design/licenses/LOTTIE-WEB-LICENSE.txt`) | [airbnb/lottie-web](https://github.com/airbnb/lottie-web) |

### Weather animations

Meteocons by Bas Milius, the Lottie animations of `@meteocons/lottie` 0.1.0, style "fill"
([basmilius/meteocons](https://github.com/basmilius/meteocons)), MIT (`assets/licenses/meteocons-lottie/LICENSE`).

### Wake word and speech

| What | Licence | Source |
| :--- | :--- | :--- |
| The wake words Okay Nabu, Hey Jarvis, Hey Mycroft and Alexa: microWakeWord models by Kevin Ahrendt | Apache 2.0 | [esphome/micro-wake-word-models](https://github.com/esphome/micro-wake-word-models), [kahrendt/microWakeWord](https://github.com/kahrendt/microWakeWord) |
| The wake word Hey openHAB: a microWakeWord model by the jVoice project | Apache 2.0; its training data's licences and credits in `assets/licenses/hey_openhab` | [jvoice-project/micro-wakeword4j](https://github.com/jvoice-project/micro-wakeword4j) |
| The wake word's audio frontend, ported from TensorFlow Lite Micro, Copyright 2018 The TensorFlow Authors | Apache 2.0 | [tensorflow/tflite-micro](https://github.com/tensorflow/tflite-micro) |
| Its FFT, ported from KISS FFT, Copyright 2003-2010 Mark Borgerding | BSD 3-Clause (`assets/licenses/KISSFFT-BSD-3-Clause.txt`) | [mborgerding/kissfft](https://github.com/mborgerding/kissfft) |
| Silero VAD v5's weights (when somebody has finished speaking) | MIT (`assets/licenses/SILERO-VAD.txt`) | [snakers4/silero-vad](https://github.com/snakers4/silero-vad) |

More on the models in `assets/licenses/WAKE-WORD.txt`. The words are their owners' names and marks.

## Website

The demo (`esp32/tools/build_demo.py`) is the ESP32's web interface with the icon set and invented data. The flasher
(`site/flash`) serves the factory images of the releases, and loads
[ESP Web Tools](https://github.com/esphome/esp-web-tools) (Apache 2.0) from unpkg.com in the browser; that is not part
of this repository or of any image.

## Build tools

`esp32/boards/nspanel/nextion/tools/nhw/` contains two modules of
[newmatik/nextion-hmi-writer](https://github.com/newmatik/nextion-hmi-writer) (MIT, Copyright 2026 Newmatik GmbH,
licence in that directory), used to build the display design. The Gradle wrapper (`android/gradlew`, `android/gradle/`) is
[Gradle](https://github.com/gradle/gradle)'s, Apache 2.0.
