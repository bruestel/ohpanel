"""
Writes the oldest chip revision the firmware runs on into its image (sdkconfig: CONFIG_ESP_REV_MIN_FULL), as ESP-IDF's
own build does and PlatformIO's does not. An older chip then refuses it: as an update the version before stays, the
bootloader does not start it.

Runs as a PlatformIO post hook (sdkconfig.<env> is there by then).
"""

import pathlib
import re

Import("env")  # noqa: F821  (injected by PlatformIO)

config = pathlib.Path(env.subst("$PROJECT_DIR")) / env.subst("sdkconfig.$PIOENV")  # noqa: F821
found = re.search(r"^CONFIG_ESP_REV_MIN_FULL=(\d+)$", config.read_text(encoding="utf-8"), re.M)
if not found:
    raise SystemExit(f"chip_revision: no CONFIG_ESP_REV_MIN_FULL in {config.name}")
oldest = int(found[1])
if oldest and env.BoardConfig().get("build.mcu") == "esp32":  # noqa: F821
    # --min-rev: the major one, what bootloaders from before ESP-IDF 4.4 look at. In place: the image's rule has the
    # action already (the platform's espidf.py adds its own options the same way).
    action = env["BUILDERS"]["ElfToBin"].action  # noqa: F821
    command = action.cmd_list
    action.cmd_list = command.replace(" -o ", f" --min-rev {oldest // 100} --min-rev-full {oldest} -o ")
    if action.cmd_list == command:
        raise SystemExit("chip_revision: the platform makes the image in another way now")
