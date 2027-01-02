"""Prepare sdkconfig.<env> for the ESP32-S3 board from boards/s3-4848s040/sdkconfig.defaults.

PlatformIO always reads the project-level sdkconfig.defaults, which targets the
4 MB ESP32 NSPanel. The S3 environment therefore layers its own defaults before
the ESP-IDF builder runs. The file is rewritten only when its content changes.
"""

import pathlib
import sys

Import("env")  # noqa: F821
sys.path.insert(0, str(pathlib.Path(env.subst("$PROJECT_DIR")) / "tools"))  # noqa: F821
import variant  # noqa: E402

name = variant.current(env)
if variant.is_nextion(name):
    sys.exit(0)
project = pathlib.Path(env.subst("$PROJECT_DIR"))
source = project / "boards" / variant.board_kind(name) / "sdkconfig.defaults"
target = project / f"sdkconfig.{name}"
text = source.read_text(encoding="utf-8")
if not target.exists() or target.read_text(encoding="utf-8") != text:
    target.write_text(text, encoding="utf-8")
