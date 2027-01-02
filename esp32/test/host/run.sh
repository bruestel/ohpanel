#!/bin/sh
# Builds and runs the host tests. cJSON comes from the managed component the
# firmware build fetched, so run a firmware build once first.
set -e
cd "$(dirname "$0")/../.."
CJSON=managed_components/espressif__cjson/cJSON
FLAGS="-std=gnu++20 -Wall -Wextra -g -fsanitize=address,undefined -I$CJSON -Iboards/nspanel"
mkdir -p test/host/build

gcc -c -g -fsanitize=address,undefined "$CJSON/cJSON.c" -o test/host/build/cJSON.o
gcc -c -g -fsanitize=address,undefined components/qrcodegen/src/qrcodegen.c -Icomponents/qrcodegen/include \
    -o test/host/build/qrcodegen.o

g++ $FLAGS -Icomponents/app_openhab/src -Icomponents/app_openhab/include -Icomponents/app_config/include \
    test/host/openhab_test.cpp components/app_openhab/src/States.cpp components/app_openhab/src/StateStream.cpp test/host/build/cJSON.o \
    -o test/host/build/openhab_test
g++ $FLAGS -Icomponents/panel/include -Icomponents/sound/include \
    test/host/schema_test.cpp components/panel/src/Schema.cpp components/sound/src/Sound.cpp test/host/build/cJSON.o \
    -o test/host/build/schema_test

g++ $FLAGS -Icomponents/nextion/include \
    test/host/nextion_test.cpp components/nextion/src/Protocol.cpp -o test/host/build/nextion_test

g++ $FLAGS -Icomponents/app_display/include -Icomponents/app_openhab/include -Icomponents/app_config/include -Iboards/nspanel/board \
    test/host/format_test.cpp components/app_display/src/Format.cpp components/app_display/src/Icons.cpp \
    test/host/build/cJSON.o -o test/host/build/format_test
python3 ../shared/design/icon_set.py --raw test/host/build/icons.bin --packed test/host/build/icons-packed.bin
g++ $FLAGS -Icomponents/app_display/include -Icomponents/app_openhab/include -Icomponents/app_config/include \
    -Icomponents/nextion/include -Icomponents/qrcodegen/include -Icomponents/sound/include \
    test/host/engine_test.cpp components/app_display/src/Engine.cpp components/app_display/src/Engine[A-Z]*.cpp \
    components/app_display/src/Format.cpp components/app_display/src/OhIcons.cpp components/sound/src/Sound.cpp \
    components/app_display/src/Logo.cpp components/app_display/src/Cover.cpp \
    components/app_display/src/Icons.cpp components/nextion/src/Protocol.cpp test/host/build/cJSON.o test/host/build/qrcodegen.o \
    -o test/host/build/engine_test

g++ $FLAGS -Icomponents/app_display/include -Icomponents/app_openhab/include -Icomponents/app_config/include \
    -Icomponents/panel/include -Icomponents/sound/include \
    test/host/sound_test.cpp components/sound/src/Sound.cpp components/panel/src/Schema.cpp test/host/build/cJSON.o \
    -o test/host/build/sound_test

g++ $FLAGS -Icomponents/app_display/include -Icomponents/app_display/src \
    test/host/png_test.cpp components/app_display/src/Png.cpp components/app_display/src/Cover.cpp \
    -lz -o test/host/build/png_test

g++ $FLAGS -DOHPANEL_HOST -Icomponents/app_display_s3/include -I$CJSON \
    test/host/s3_assets_test.cpp components/app_display_s3/src/S3Assets.cpp test/host/build/cJSON.o \
    -lz -o test/host/build/s3_assets_test
g++ $FLAGS -DOHPANEL_HOST -Itest/host/stubs -Icomponents/app_display_s3/include -Icomponents/app_display/include -Icomponents/app_openhab/include \
    -Icomponents/app_config/include -I$CJSON -Icomponents/nextion/include \
    test/host/s3_renderer_test.cpp components/app_display_s3/src/S3Renderer.cpp components/app_display_s3/src/S3Assets.cpp \
    test/host/build/cJSON.o -lz -o test/host/build/s3_renderer_test

test/host/build/openhab_test > /dev/null && echo "openhab: all checks passed"
test/host/build/format_test test/host/build/icons.bin
test/host/build/engine_test test/host/build/icons.bin
test/host/build/png_test
test/host/build/s3_assets_test
test/host/build/s3_renderer_test components/app_display_s3/src/s3_assets.bin
test/host/build/nextion_test
test/host/build/schema_test
test/host/build/sound_test
node test/host/melody_test.js
python3 tools/check_names.py
python3 tools/gen_oh_icons.py --check
python3 test/host/badge_test.py
python3 test/host/s3_layout_test.py
