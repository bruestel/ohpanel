#!/usr/bin/env python3
"""
The configuration reference's pictures of the NSPanel Pro (docs/panel-config.md): the demo's pages
(esp32/demo/config.json) as a panel draws them, docs/images/screens/<pro-gen2|pro-120>/<name>.jpg. The panel only draws them
(POST /api/v1/preview): its own configuration stays as it is. It should be connected to an openHAB with the demo's
items (docs/openhab-items.md), else the values are missing. The NSPanel's pictures: esp32/tools/screenshots.mjs.

    OHPANEL_AUTH=user:password android/tools/pro_screenshots.py pro-gen2 https://<panel>:8443
    OHPANEL_AUTH=user:password android/tools/pro_screenshots.py pro-120 https://<panel>:8443
"""

import base64
import json
import os
import pathlib
import ssl
import sys
import time
import urllib.request

ROOT = pathlib.Path(__file__).resolve().parents[2]
# the picture's name (as docs/images/screens/display-<name>.png) and the demo's page
PAGES = {"home": "home", "buttons": "kitchen", "light": "counter", "cover": "blind-kitchen", "cover-group": "blinds-all",
         "thermostat": "thermostat", "media": "speaker", "favorites": "radio", "weather": "weather",
         "entities-list": "washer", "entities-rows": "plants", "entities-cards": "energy", "qr": "guest-wifi",
         "keypad": "alarm"}


def main():
    if len(sys.argv) != 3 or sys.argv[1] not in ("pro-gen2", "pro-120"):
        sys.exit(__doc__)
    out = ROOT / "docs/images/screens" / sys.argv[1]
    out.mkdir(parents=True, exist_ok=True)
    config = json.loads((ROOT / "esp32/demo/config.json").read_text())
    tls = ssl.create_default_context()
    tls.check_hostname, tls.verify_mode = False, ssl.CERT_NONE   # a panel's own certificate
    headers = {"Content-Type": "application/json"}
    if os.environ.get("OHPANEL_AUTH"):
        headers["Authorization"] = "Basic " + base64.b64encode(os.environ["OHPANEL_AUTH"].encode()).decode()

    def draw(page):
        body = json.dumps({"config": config, "page": page}).encode()
        request = urllib.request.Request(sys.argv[2].rstrip("/") + "/api/v1/preview", body, headers)
        with urllib.request.urlopen(request, context=tls, timeout=30) as answer:
            return json.load(answer)

    # twice: a group's members, the stations and a cover are asked for only as their page is drawn
    for page in PAGES.values():
        draw(page)
    time.sleep(2)
    for name, page in PAGES.items():
        shot = draw(page)
        (out / f"{name}.jpg").write_bytes(base64.b64decode(shot["image"].split(",", 1)[1]))
        print(f"{name}: {shot['width']}x{shot['height']}")


if __name__ == "__main__":
    main()
