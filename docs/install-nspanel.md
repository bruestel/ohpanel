# Installation: NSPanel

From the box to the first page of your own, for the Sonoff NSPanel with an ESP32. The first installation needs a serial
cable once; everything after that, the updates of the firmware and of the display's design, comes over WiFi from the
panel's web interface.

OHpanel needs the ESP32 in its revision 3 or later, which every NSPanel we know of has. Look before you erase anything:
`esptool --chip esp32 chip_id` names it ("ESP32-D0WD-V3 (revision v3.0)"). On an older one the panel does not start with
OHpanel, and its firmware from before is gone unless you have a backup. An update from the web interface is refused there.

> [!IMPORTANT]
> The **NSPanel Pro** is a different device with an installation of its own, without opening it:
> [Installation: NSPanel Pro](install-nspanel-pro.md).

**Contents:** Your panel: [EU](#nspanel-eu), [US](#nspanel-us), [US landscape](#nspanel-us-landscape) ·
[What you need](#what-you-need) · [Safety](#safety) · [Open the panel](#open-the-panel) ·
[Connect the serial adapter](#connect-the-serial-adapter) · [Flash](#flash) · [Join your WiFi](#join-your-wifi) ·
[Connect openHAB](#connect-openhab) · [Write the display design](#write-the-display-design) ·
[Your first pages](#your-first-pages) · [Updates](#updates) · [More panels](#more-panels) ·
[A certificate of your own](#a-server-certificate-of-your-own) ·
[When something goes wrong](#when-something-goes-wrong)

## Your panel

Each panel has a firmware and a display design of its own. The steps are the same for all of them; what differs, the
files and the wiring, is here. This guide names the EU's files: **on a US panel take the ones of your section.**

| | [NSPanel EU](#nspanel-eu) | [NSPanel US](#nspanel-us) | [NSPanel US landscape](#nspanel-us-landscape) |
|---|---|---|---|
| Looks | square | tall, upright | the US panel on its side, its buttons on the right |
| Files begin with | `ohpanel-nspanel-eu-` | `ohpanel-nspanel-us-` | `ohpanel-nspanel-us-landscape-` |

### NSPanel EU

*The square one, for an EU wall box.*

**Files** in `ohpanel-nspanel-eu-<version>.zip`:

| File | For |
|---|---|
| `ohpanel-nspanel-eu-factory-<version>.bin` | the first flash |
| `ohpanel-nspanel-eu-display-<version>.tft` | the display's design |
| `ohpanel-nspanel-eu-firmware-<version>.bin` | updates later |

**Wiring:** the main board has a 5-pin header, **IO0 · GND · ESP_RX · ESP_TX · 3V3**. For flashing, tie IO0 to ground,
for example to one of the two lower pins of the header J2.

| Panel | Adapter |
|---|---|
| IO0 | to GND on the panel (flashing only) |
| GND | GND |
| ESP_RX | TX |
| ESP_TX | RX |
| 3V3 | 3.3 V |

![The panel opened: the serial header top right, the bridge from IO0 to ground on the left](images/nspanel-open-wired.jpg)

![The serial header close up and where each pin goes](images/nspanel-serial-pins.jpg)

![IO0 bridged to a ground pin of J2](images/nspanel-io0-to-gnd.jpg)

### NSPanel US

*The tall one, for a US wall box, upright.*

**Files** in `ohpanel-nspanel-us-<version>.zip`:

| File | For |
|---|---|
| `ohpanel-nspanel-us-factory-<version>.bin` | the first flash |
| `ohpanel-nspanel-us-display-<version>.tft` | the display's design |
| `ohpanel-nspanel-us-firmware-<version>.bin` | updates later |

**Wiring:** the main board has the header J1, **IO0 · GND · RX · TX · 3V3**. For flashing, tie IO0 to ground: the pad
**GND** under the small 2 x 4 header, beside **5VA**.

| Panel | Adapter |
|---|---|
| IO0 | to GND on the panel (flashing only) |
| GND | GND |
| RX | TX |
| TX | RX |
| 3V3 | 3.3 V |

![The US version's main board: the serial header J1 left of the metal can, under it the pads GND and 5VA](images/nspanel-us-serial-pins.jpg)

![The US version wired: the adapter on J1, IO0 bridged to the pad GND beside 5VA](images/nspanel-us-open-wired.jpg)

### NSPanel US landscape

*The same US panel mounted on its side, its buttons on the right.*

**Files** in `ohpanel-nspanel-us-landscape-<version>.zip`:

| File | For |
|---|---|
| `ohpanel-nspanel-us-landscape-factory-<version>.bin` | the first flash |
| `ohpanel-nspanel-us-landscape-display-<version>.tft` | the display's design |
| `ohpanel-nspanel-us-landscape-firmware-<version>.bin` | updates later |

**Wiring:** as the [NSPanel US](#nspanel-us), it is the same board.

**Turning it later:** a US panel takes the firmware of either of its two, upright or landscape. Install the other one
under **Firmware → Firmware update**, then write its display design. No cable is needed. (An EU panel refuses the US
files and the other way round.)

## What you need

- the NSPanel (EU or US)
- a **USB serial adapter that works at 3.3 V** (CP2102, CH340, FT232 ...; one with a 3.3 V / 5 V jumper set to 3.3 V)
- **5 jumper wires** (female, for the panel's pin header) and one more to bridge IO0 to ground
- a small **flat screwdriver** or another thin tool to open the case
- a computer with Chrome or Edge (for the [browser flasher](https://bruestel.github.io/ohpanel/flash/)) or with
  [esptool](https://docs.espressif.com/projects/esptool/en/latest/esp32/installation.html)
- the zip for [your panel](#your-panel) from the
  [latest release](https://github.com/bruestel/ohpanel/releases/latest), unpacked
- **openHAB**, reachable from the panel's WiFi

## Safety

> [!CAUTION]
> The NSPanel runs on mains voltage. **Take it off the wall and disconnect it from mains before you open it**,
> and never connect mains while it is open or while the serial adapter is connected: the adapter powers the
> panel with 3.3 V, which is all the flashing needs.

- Use **3.3 V**, not 5 V, on the 3V3 pin.
- The pins of the header are fragile; pull the wires off straight.
- Keep the screws and the small parts together.

## Open the panel

Take the panel off its wall box and disconnect it from mains. Lever the front off the back carefully, with the
flat screwdriver or any other thin tool; the main board with the ESP32 sits behind the display. Lay the front face down.
A metal plate lies behind the main board: keep the board raised a little off it while you work, so that no pin
or wire touches the plate.
[blakadder's teardown](https://blakadder.com/nspanel-teardown/) shows where to lever and the board in detail.

## Connect the serial adapter

Which pin goes where, with photos: [NSPanel EU](#nspanel-eu), [NSPanel US](#nspanel-us) (upright and landscape).

RX and TX cross: the panel's RX goes to the adapter's TX and the other way round. IO0 is tied to ground for flashing
only.

Connect the adapter's 3.3 V last (or plug the adapter into the computer last): with IO0 on ground while the
panel gets power, the ESP32 starts its bootloader and waits for the flash.

## Flash

Coming from other firmware (Sonoff's own, Tasmota, ESPHome), erase the flash first: their settings are not
taken over. To keep Sonoff's own firmware, save it before: `esptool --port /dev/ttyUSB0 read_flash 0 0x400000
nspanel-stock.bin` (4 MB, about a minute at `--baud 921600`); `write_flash 0 nspanel-stock.bin` brings it back.
The display's design cannot be saved: a Nextion display can only be written, not read. Flash over the
serial port even where the other firmware could take OHpanel over WiFi (Tasmota's update can): that keeps its partition table, in which OHpanel cannot store its configuration nor update itself.

**In the browser** (Chrome or Edge): open the [OHpanel flasher](https://bruestel.github.io/ohpanel/flash/),
click *Connect*, choose the adapter's port and *Install OHpanel*. Tick *Erase device* to erase it first.

**With esptool** (the file from the release's zip; the port is `COM3` or similar on Windows):

    esptool --chip esp32 --port /dev/ttyUSB0 --after no_reset erase_flash
    esptool --chip esp32 --port /dev/ttyUSB0 --baud 460800 write_flash 0x0 ohpanel-nspanel-eu-factory-<version>.bin

`--after no_reset` keeps the panel in its bootloader after the erase. Without it, or when esptool cannot connect
for the second command, put the panel back into the bootloader: power off, IO0 on ground, power on.

When it is written: take the wire off IO0 and disconnect the adapter. Close the case, put the panel back on the
wall and switch mains on: it starts OHpanel.

> [!NOTE]
> The serial adapter's 3.3 V are enough for flashing, not for running OHpanel: once the WiFi starts, a panel fed
> by the adapter may restart again and again. Run it mounted, on mains, and write the display design from there.

## Join your WiFi

Switched on, the panel opens an **open WiFi network named `ohpanel-xxxxxx`** (the last six characters of its
address). Join it with a phone or a computer, then open the setup page at `http://192.168.4.1` in the browser; it does
not open by itself.

> [!NOTE]
> The display still shows the design of the firmware before (Sonoff's, say) until you write OHpanel's in a few
> steps: find the network in your WiFi list, not on the screen. Once OHpanel's design runs, the panel's start
> page shows the network and a QR code to join it.

Choose your WiFi and enter its password. The panel joins it, the hotspot closes, and the panel is reachable at
`http://ohpanel-xxxxxx.local` (or its address from your router). The web interface:

![The web interface: the preview of the display and the configuration](images/screens/web-panel.png)

Give it a name of its own under **Device** (`ohpanel-kitchen`): it becomes the panel's `.local` name too.

Set a password under **Security**. Until then the web interface is open to everyone in your network, and over http it
answers only under its address, a name of the home network (`ohpanel-kitchen.local`) or one added under **Security, The
panel's names**: so no web page can reach it through your browser.

## Connect openHAB

Under **openHAB**, the panel looks for openHAB in your network and offers what it finds; or enter its address
(`openhab.local:8080`). Over https it offers to trust openHAB's own certificate and shows its fingerprint to
compare.

openHAB lets clients read and command items without a login by default (its *implicit user role*). If you have
turned that off (recommended), create an account with the *user* role for the panels, and an **API token**
for it in openHAB (its profile → *Create new API token*), and enter the token here. **Test connection**, then
**Save**.

## Write the display design

Under **Firmware → Display firmware**, choose the display design of [your panel](#your-panel),
`ohpanel-nspanel-eu-display-<version>.tft` on an EU one (the page names the file it wants), and write it. It takes about
**15 minutes** over WiFi; the screen stays dark meanwhile, then shows OHpanel's start page.

> [!TIP]
> The firmware knows which design it was built for: while the display runs another one, every page of the web
> interface says so and names the file. Firmware and display design of the same release belong together.

> [!NOTE]
> Write it with the panel on mains: the serial adapter cannot feed the display while it takes a new design.

## Your first pages

Under **Panel**, the preview shows the display as it is now. **Edit** above it turns it into the editor: tap a
tile to change it, a `+` to add one, the title to rename the page, drag a tile onto another place to move it.
A page's type (buttons, light, cover, media, entities, weather, ...) decides what it shows; the items come from
openHAB, with a search. Saved, the panel shows it at once.

![The editor](images/screens/web-editor.png)

The [panel configuration](panel-config.md) describes every page type and option, and the JSON the web interface
writes. The [demo](https://bruestel.github.io/ohpanel/demo/) has an example of each.

## Updates

The simplest way is **Firmware → Check for updates**: the web interface finds the latest release and installs its
firmware with one click, then offers the display design if the release has a new one. The browser needs the internet
for this, the panel does not.

By hand: **Firmware → Firmware update**, choose the firmware of [your panel](#your-panel) from the release's zip
(`ohpanel-nspanel-eu-firmware-<version>.bin` on an EU one). The panel writes it, restarts and keeps everything it was
set up with. If the release has a new display design, the web interface asks for it: write it as above.

A new image is tried first: if it does not come up and reach the network, the panel goes back to the one before.

## More panels

Each panel is set up on its own. To start a second one like the first:

- **Maintenance → Backup** on the first, with the panel configuration (and, if you like, the passwords: the
  WiFi password, the openHAB token, the web password), and **Restore** it on the new one, in its setup
  hotspot, before it even has a network. Then give it its own name under **Device**.
- **HTTPS:** each panel makes a certificate authority (CA) of its own, to be trusted once per device. For
  several panels, make one CA (`tools/make_ca.sh "My home CA"`) and upload it to each under
  **Security → Use your own CA**: then your devices trust all panels at once. The server certificate the CA
  issues is valid for 90 days and is issued anew 30 days before it runs out, by the same CA: a device that trusts
  the CA notices nothing (a browser where the certificate was only accepted, not the CA trusted, asks again then). The dates come from the panel's clock:
  from NTP, else from openHAB's answers (a network without internet).
- **A certificate of your own**, from Let's Encrypt for example: see below.

## A server certificate of your own

**Security → Use your own server certificate** takes a finished certificate instead of one the panel issues: the
file with its chain (`fullchain`) and its private key, unencrypted. It is used as it is, whatever address or name the
panel goes by, so open the panel under the name it was made for. A Let's Encrypt certificate is no CA: **Use your
own CA** refuses it. **Stop using it** goes back to the panel's own; **Make new keys** and a new CA do that too.

The panel does not renew it. A Let's Encrypt certificate runs out after 90 days, so let the client that fetched it
send each new one, with the panel's login. Upload the first one with its key in the web interface. After that the
certificate alone is enough, as long as the renewal keeps the key: the private key does not travel again.

    jq -n --rawfile cert fullchain.cer '{cert: $cert}' |
        curl -fsS -u admin:password --data-binary @- https://panel.myhome.example/api/v1/tls/server

acme.sh keeps the key unless told otherwise; certbot makes a new one unless it runs with `--reuse-key`. A certificate
with a new key is refused and the old one stays in use: send that key too, as `{cert: $cert, key: $key}`. The panel's
https server restarts with the new certificate. `{"remove": true}` goes back to the panel's own.

A renewal comes about 30 days before the end, so the panel still answers with a valid certificate and curl needs no
`-k`. Should it have run out, do not just add `-k`, and do not send this over http: the login goes along, and whoever
reads it can upload a certificate of their own. Pin the key instead. It stays the same, so an expired certificate
still proves it is your panel, and curl stops before it sends the login to any other:

    pin=$(openssl x509 -in fullchain.cer -noout -pubkey | openssl pkey -pubin -outform der |
        openssl dgst -sha256 -binary | base64)
    jq -n --rawfile cert fullchain.cer '{cert: $cert}' |
        curl -fsS -k --pinnedpubkey "sha256//$pin" -u admin:password --data-binary @- \
            https://panel.myhome.example/api/v1/tls/server

With [acme.sh](https://github.com/acmesh-official/acme.sh), a deploy hook does this at each renewal. Save it as
`~/.acme.sh/deploy/ohpanel.sh`:

```sh
#!/usr/bin/env sh
# acme.sh --deploy -d panel.myhome.example --deploy-hook ohpanel
ohpanel_deploy() {
  _cfullchain="$5"
  _getdeployconf DEPLOY_OHPANEL_URL
  _getdeployconf DEPLOY_OHPANEL_USER
  _getdeployconf DEPLOY_OHPANEL_PASSWORD
  _savedeployconf DEPLOY_OHPANEL_URL "$DEPLOY_OHPANEL_URL"
  _savedeployconf DEPLOY_OHPANEL_USER "$DEPLOY_OHPANEL_USER"
  _savedeployconf DEPLOY_OHPANEL_PASSWORD "$DEPLOY_OHPANEL_PASSWORD"
  jq -n --rawfile cert "$_cfullchain" '{cert: $cert}' |
    curl -fsS -u "$DEPLOY_OHPANEL_USER:$DEPLOY_OHPANEL_PASSWORD" --data-binary @- \
      "$DEPLOY_OHPANEL_URL/api/v1/tls/server"
}
```

Set the three values once for the first deploy; acme.sh keeps them and runs the hook after each renewal:

    export DEPLOY_OHPANEL_URL=https://panel.myhome.example DEPLOY_OHPANEL_USER=admin DEPLOY_OHPANEL_PASSWORD=...
    acme.sh --deploy -d panel.myhome.example --deploy-hook ohpanel

## When something goes wrong

**The panel's network does not show up.** The hotspot opens when the panel has no network to join. If it was
set up before, it tries that network first; the hotspot follows when it is not reached. Is IO0 still on ground?
Then the bootloader waits instead of starting OHpanel.

**Writing the display design stops.** Start it again; the panel switches the display off and on when a broken
upload left it stuck. A weak WiFi makes it slow, not wrong: it may take 20 minutes. If the log says
`display answered 0x00 instead of 0x05` at every speed and the panel runs on the serial adapter, the adapter may
not give the display enough power: put the panel on mains and try again.

**The screen says nothing, the web interface works.** The display runs another design: write
the one of your panel ([above](#write-the-display-design)).

**The web password is forgotten.** Hold **both buttons for 15 seconds**: the factory reset erases everything
(WiFi, passwords, openHAB, the configuration; not the firmware and the display design), and the panel opens
its hotspot again. A backup restores the rest.

**It crashed or restarts.** **Diagnostics** shows the reason of the last start, the log and a core dump if
there is one; [Crash analysis](crash-analysis-nspanel.md) explains how to read it.

**Reporting a problem:** [open an issue](https://github.com/bruestel/ohpanel/issues) with the firmware version
(Status), what you did and what happened, a photo of the screen if it matters, and the log from Diagnostics.
