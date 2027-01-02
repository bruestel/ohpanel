#!/usr/bin/env python3
"""
A release's downloads: a zip per panel variant that has a display design (tools/variant.py),
dist/ohpanel-<board>-<version>.zip (ohpanel-nspanel-eu-1.0.0.zip), with that panel's binaries and the licences that
have to go with every copy of them (the fonts' licences ask for that; see THIRD-PARTY-NOTICES.md).

    pio run $(python3 tools/variant.py)       # the firmware images, a set per variant
    boards/nspanel/nextion/build.sh <variant> # the display design (Nextion Editor under wine), kept in
                                              # boards/nspanel/nextion/display/ -- committed: CI cannot build it
    tools/make_release.py                     # dist/ohpanel-<board>-<version>.zip, one per variant, and
                                              # dist/elf-ohpanel-<version>.zip: the firmware's .elf of each,
                                              # to decode a core dump (docs/crash-analysis-nspanel.md)

A tag v<version> does all but the display design on GitHub (.github/workflows/release.yml) and publishes the release.

The version is the firmware's (git describe, as the build stamps it); the display design is the one the variant's
firmware expects (display-manifest-<variant>.json). Refused when a part is missing or the tree has uncommitted changes
(the firmware would call itself <version>-dirty).
"""

import glob
import hashlib
import json
import pathlib
import sys
import zipfile

ROOT = pathlib.Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "tools"))
import variant  # noqa: E402

IDF = pathlib.Path.home() / ".platformio" / "packages" / "framework-espidf"

# the licences of what the images contain: (path, name in the zip's licences/)
LICENCES = [
    (ROOT.parent / "shared/design/fonts/UFL.txt", "Ubuntu-font-UFL.txt"),
    (ROOT.parent / "shared/design/fonts/OFL.txt", "Noto-Sans-OFL.txt"),
    (ROOT.parent / "shared/design/fonts/MDI-LICENSE.txt", "Material-Design-Icons-LICENSE.txt"),
    (ROOT.parent / "shared/design/meteocons/LICENSE", "Meteocons-LICENSE.txt"),
    (ROOT / "components/qrcodegen/LICENSE", "qrcodegen-LICENSE.txt"),
    (ROOT / "managed_components/espressif__cjson/cJSON/LICENSE", "cJSON-LICENSE.txt"),
    (ROOT / "managed_components/defensiblelogic__lowzag/LICENSE", "lowzag-LICENSE.txt"),
    (ROOT / "managed_components/espressif__mdns/LICENSE", "esp-mdns-LICENSE.txt"),
    (IDF / "LICENSE", "ESP-IDF-LICENSE.txt"),
    (IDF / "components/freertos/FreeRTOS-Kernel/LICENSE.md", "FreeRTOS-Kernel-LICENSE.md"),
    (IDF / "components/lwip/lwip/COPYING", "lwIP-COPYING.txt"),
    (IDF / "components/mbedtls/mbedtls/LICENSE", "MbedTLS-LICENSE.txt"),
]


def one(pattern):
    found = sorted(glob.glob(str(pattern)))
    if len(found) != 1:
        sys.exit(f"make_release: expected one {pattern}, found {len(found)}")
    return pathlib.Path(found[0])


# what the README says of each variant's files
PANELS = {"eu": "the Sonoff NSPanel EU", "us": "the Sonoff NSPanel US (portrait)",
          "us-landscape": "the Sonoff NSPanel US on its side, its buttons on the right (landscape)",
          "s3-4848s040": "the ESP32-S3-4848S040 (Guition, Sunton, JCZN), 480x480"}

# only in the images of a panel without a Nextion display
LVGL_LICENCES = [
    (ROOT / "managed_components/lvgl__lvgl/LICENCE.txt", "LVGL-LICENCE.txt"),
    (ROOT / "managed_components/espressif__esp_lvgl_port/license.txt", "esp-lvgl-port-LICENSE.txt"),
    (ROOT / "components/app_display_s3/THORVG-LICENSE.txt", "ThorVG-LICENSE.txt"),
    (ROOT.parent / "android/app/src/main/assets/licenses/meteocons-lottie/LICENSE", "Meteocons-Lottie-LICENSE.txt"),
]


def files(name):
    """(version, firmware, factory image, display firmware) of a panel variant; None for the last where the
    firmware draws the display itself."""
    board = variant.board(name)
    firmware = one(variant.build_dir(name) / f"ohpanel-{board}-firmware-*.bin")
    version = firmware.stem.removeprefix(f"ohpanel-{board}-firmware-")
    if version.endswith("-dirty"):
        sys.exit(f"make_release: the firmware is {version}: commit first, then build again")
    factory = one(variant.build_dir(name) / f"ohpanel-{board}-factory-{version}.bin")
    if not variant.is_nextion(name):
        return version, firmware, factory, None
    design = json.loads(variant.manifest(name).read_text(encoding="utf-8"))["design"]
    tft = ROOT / "boards" / "nspanel" / "nextion" / "display" / f"ohpanel-{board}-display-{design}.tft"
    if not tft.exists():
        sys.exit(f"make_release: {tft.relative_to(ROOT)} is missing: run boards/nspanel/nextion/build.sh {name} and "
                 "commit it")
    return version, firmware, factory, tft


def main():
    names = variant.designed()
    if not names:
        sys.exit("make_release: no panel variant has a display design")
    sets = {name: files(name) for name in names}
    versions = {v for v, *_ in sets.values()}
    if len(versions) != 1:
        sys.exit(f"make_release: the variants' firmware differ in version ({', '.join(sorted(versions))}): build all "
                 "from one commit")
    version = versions.pop()
    missing = [str(p) for p, _ in LICENCES + LVGL_LICENCES if not p.exists()]
    if missing:
        sys.exit("make_release: licences missing:\n  " + "\n  ".join(missing))
    (ROOT / "dist").mkdir(exist_ok=True)
    for name, (_, firmware, factory, tft) in sets.items():
        board = variant.board(name)
        nextion = variant.is_nextion(name)
        licences = LICENCES + ([] if nextion else LVGL_LICENCES)
        out = ROOT / "dist" / f"ohpanel-{board}-{version}.zip"
        top = f"ohpanel-{board}-{version}"
        readme = (f"OHpanel {version} for {PANELS[name]} -- https://github.com/bruestel/ohpanel\n"
                  f"Only for this panel ({board}): the other's firmware is refused, its zip is the other download.\n"
                  f"\n{factory.name}\n    the first installation, over the serial port, at offset 0\n"
                  + ("    (docs/install-nspanel.md; or in the browser: https://bruestel.github.io/ohpanel/flash/)\n"
                     if nextion else "") +
                  f"{firmware.name}\n    an update over WiFi: Settings > Firmware > Firmware update\n"
                  + (f"{tft.name}\n    the display design: Settings > Firmware > Display firmware (about 15 minutes)\n"
                     if tft else "") +
                  "\nLICENSE, THIRD-PARTY-NOTICES.md and licences/: what the images contain and under which licences.\n")
        with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as z:
            for path in filter(None, (firmware, factory, tft)):
                z.write(path, f"{top}/{path.name}")
            for path in (ROOT.parent / "LICENSE", ROOT.parent / "THIRD-PARTY-NOTICES.md"):
                z.write(path, f"{top}/{path.name}")
            for path, lic in licences:
                z.write(path, f"{top}/licences/{lic}")
            z.writestr(f"{top}/README.txt", readme)
        print(f"release: {out.relative_to(ROOT)} ({out.stat().st_size // 1024} KB)")
    elfs(sets, version)


def elfs(sets, version):
    """dist/elf-ohpanel-<version>.zip: the firmware.elf of each variant, named after the start of its SHA-256 as a core
    dump names it (crash.elf_sha256, tools/archive_elf.py). Not named ohpanel-*.zip: the Pages site takes those apart
    (tools/pages_updates.py), and needs none of this."""
    out = ROOT / "dist" / f"elf-ohpanel-{version}.zip"
    top = f"elf-ohpanel-{version}"
    with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as z:
        for name in sets:
            elf = variant.build_dir(name) / "firmware.elf"
            if not elf.exists():
                sys.exit(f"make_release: {elf.relative_to(ROOT)} is missing")
            sha = hashlib.sha256(elf.read_bytes()).hexdigest()[:9]
            z.write(elf, f"{top}/ohpanel-{variant.board(name)}-{version}-{sha}.elf")
        for path in (ROOT.parent / "LICENSE", ROOT.parent / "THIRD-PARTY-NOTICES.md"):
            z.write(path, f"{top}/{path.name}")
        for path, lic in LICENCES + LVGL_LICENCES:
            z.write(path, f"{top}/licences/{lic}")
        z.writestr(f"{top}/README.txt",
                   f"OHpanel {version}: the firmware's .elf of each panel variant, to decode a core dump "
                   "(docs/crash-analysis-nspanel.md).\nThe name ends in the start of the ELF's SHA-256, as the web "
                   "interface's crash line names it (crash.elf_sha256).\n")
    print(f"release: {out.relative_to(ROOT)} ({out.stat().st_size // 1024} KB)")


if __name__ == "__main__":
    main()
