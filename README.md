<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="logo/ohpanel-logo-dark.svg">
    <img src="logo/ohpanel-logo.svg" alt="OHpanel" width="380">
  </picture>
</p>

<p align="center">
  Turns the Sonoff NSPanel, the NSPanel Pro and the ESP32-S3-4848S040 into a panel for <a href="https://www.openhab.org">openHAB</a>, with nothing in between.<br>
  <b><a href="https://bruestel.github.io/ohpanel/demo/">Try the demo</a></b> ·
  <a href="#supported-panels">Supported panels</a> ·
  <a href="#installation">Install</a> ·
  <a href="docs/panel-config.md">Configure</a>
</p>

<p align="center"><img src="docs/images/hero.png" alt="The home screen on the NSPanel and the ESP32-S3-4848S040, and the web interface" width="900"></p>

Item states arrive over openHAB's event stream, commands go to its REST API. No MQTT broker, no rules to keep the
panel in sync, no Home Assistant. The panel is set up in its own web interface, which shows a live preview of the
display: what you change there is what the panel shows.

OHpanel comes in two forms, with the same pages and the same configuration: a **firmware** for the
NSPanel (ESP32) and the ESP32-S3-4848S040, in place of the manufacturer's, and an **Android app** for the NSPanel Pro,
beside the eWeLink app.

## Supported panels

| Panel | Screen | OHpanel is | Status | Installation |
|---|---|---|---|---|
| **NSPanel EU** (square) | 480 x 320 | the firmware | ✅ Stable | [Guide](docs/install-nspanel.md#nspanel-eu) |
| **NSPanel US** (tall, upright) | 320 x 480 | the firmware | ✅ Stable | [Guide](docs/install-nspanel.md#nspanel-us) |
| **NSPanel US** on its side, buttons on the right | 480 x 320 | the firmware | ✅ Stable | [Guide](docs/install-nspanel.md#nspanel-us-landscape) |
| **NSPanel Pro Gen2** (86 type, two relays) | 480 x 480 | an Android app | 🧪 Experimental, tested | [Guide](docs/install-nspanel-pro.md#nspanel-pro-gen2) |
| **NSPanel Pro 120** (first generation), lying or upright | 1334 x 750 | an Android app | 🧪 Experimental, tested | [Guide](docs/install-nspanel-pro.md#nspanel-pro-120) |
| **ESP32-S3-4848S040** (Guition, Sunton, JCZN) | 480 x 480 | the firmware | 🧪 Experimental, new | [Guide](docs/esp32-s3-4848s040.md#installation) |
| **NSPanel Pro 86** (first generation) | 480 x 480 | an Android app | ❔ Should run, not tested | [Guide](docs/install-nspanel-pro.md#nspanel-pro-86-first-generation) |

- **Stable:** in every [release](https://github.com/bruestel/ohpanel/releases/latest), with updates from the web interface.
- **Experimental:** runs on the author's panels and changes often. The NSPanel Pro is in every release since 0.29.0, the
  ESP32-S3-4848S040 from the next one on, both with updates from the web interface.
- **Not tested:** nobody has tried it yet. [Tell us](https://github.com/bruestel/ohpanel/issues) if you do.

## What it does

- **Pages of your own**, configured as JSON or clicked together in the web interface: buttons, lists of
  values, lights (brightness, colour temperature, colour wheel), covers and awnings (alone or as a group, with
  presets), thermostats, a keypad (an alarm system's modes, a door code), a media player with its cover and a
  station list, the weather forecast, QR codes, a picture (a camera's snapshot)
- **A home screen** with the weather, temperatures, status icons and shortcuts (animated, e.g. a turning
  washing machine), two info lines (the next bus, say) and the panel's two relays, which openHAB can switch too: on
  the NSPanel with its two hardware buttons, on the NSPanel Pro Gen2 and the ESP32-S3-4848S040 (with a relay module)
  with buttons on the screen
- **openHAB in charge**: notifications as cards over the page (a warning, an alert), and a page opened by an
  item, e.g. the alarm's keypad when the door opens
- **Sound** from the panel's buzzer (on the NSPanel Pro its speaker, on the ESP32-S3-4848S040 one you connect): a tone for touches and one per notification level, their
  volumes and a tone or a melody (RTTTL) to play set by items (the doorbell on the panel)
- **Setup and updates over WiFi:** the panel finds openHAB in the network and is updated from its web interface; only
  the first installation of a firmware needs a cable
- **Themes**: five backgrounds (Aurora, Black, Dunes, Forest and White, a light one: black on white, a ring
  marks what is on), each with its own accent and text colours; any of the three colours can be set to one of your
  own
- **Night and idle**: dimmed when idle, off at night, back to home after a while
- **HTTPS** with a certificate authority of the panel's own, or one shared by all your panels
- **Backups** of everything, to move a configuration to another panel, also between NSPanel and NSPanel Pro

Only on the **NSPanel Pro**: a [Spotify player](docs/panel-config.md#spotify) for Sonos speakers and Spotify Connect devices
(playlists, albums, search; each of the family with an account of their own), a camera's stream or a video as a page,
starting other apps, brightness by the light sensor and waking as someone comes close
([all differences](docs/panel-config.md#nspanel-pro)).

On the **NSPanel Pro** and the **ESP32-S3-4848S040**: moving weather icons, a background picture of your own, covers and
camera pictures shown as they are, and pages that follow the finger. The ESP32-S3-4848S040 also takes a
[relay module, a temperature and humidity sensor or a speaker](docs/esp32-s3-4848s040.md#connections).

## Screens

The home screen on the NSPanel Pro 120 and Gen2 and on the ESP32-S3-4848S040:

<p>
<img src="docs/images/nspanel-pro/home-120.png" alt="NSPanel Pro 120" height="250">
<img src="docs/images/nspanel-pro/home-gen2.png" alt="NSPanel Pro Gen2" height="250">
<img src="docs/images/s3-4848s040/display-home.png" alt="ESP32-S3-4848S040" height="250">
</p>

The pages, on the NSPanel EU; the other panels show the same ones at their own size:

<table>
<tr>
<td><img src="docs/images/screens/display-home.png" alt="Home screen"></td>
<td><img src="docs/images/screens/display-buttons.png" alt="Buttons"></td>
<td><img src="docs/images/screens/display-light.png" alt="Light"></td>
</tr>
<tr><td align="center">Home</td><td align="center">Buttons</td><td align="center">Light</td></tr>
<tr>
<td><img src="docs/images/screens/display-cover.png" alt="Cover"></td>
<td><img src="docs/images/screens/display-cover-group.png" alt="Cover group"></td>
<td><img src="docs/images/screens/display-thermostat.png" alt="Thermostat"></td>
</tr>
<tr><td align="center">Cover with presets</td><td align="center">A group of covers</td><td align="center">Thermostat</td></tr>
<tr>
<td><img src="docs/images/screens/display-media.png" alt="Media player"></td>
<td><img src="docs/images/screens/display-favorites.png" alt="Stations"></td>
<td><img src="docs/images/screens/display-weather.png" alt="Weather"></td>
</tr>
<tr><td align="center">Media player</td><td align="center">Stations</td><td align="center">Weather</td></tr>
<tr>
<td><img src="docs/images/screens/display-entities-cards.png" alt="Values as cards"></td>
<td><img src="docs/images/screens/display-entities-rows.png" alt="Values as rows"></td>
<td><img src="docs/images/screens/display-qr.png" alt="QR code"></td>
</tr>
<tr><td align="center">Values as cards</td><td align="center">Values as rows, coloured by rules</td><td align="center">Guest WiFi as a QR code</td></tr>
<tr>
<td><img src="docs/images/screens/display-keypad.png" alt="Keypad"></td>
<td><img src="docs/images/screens/display-waste.png" alt="Waste collection"></td>
<td><img src="docs/images/screens/display-info.png" alt="Panel info"></td>
</tr>
<tr><td align="center">An alarm system's keypad</td><td align="center">Waste collection, by date</td><td align="center">Panel info</td></tr>
<tr>
<td><img src="docs/images/screens/display-notification-warning.png" alt="A warning"></td>
<td><img src="docs/images/screens/display-notification-alert.png" alt="An alert"></td>
<td><img src="docs/images/screens/display-notification-info.png" alt="A notice"></td>
</tr>
<tr><td align="center">Notifications from openHAB:<br>a warning</td><td align="center">an alert</td><td align="center">a notice; a touch closes it</td></tr>
</table>

Only on the NSPanel Pro, the [Spotify page](docs/panel-config.md#spotify) with its player, playlists and search (here with invented
music):

<p>
<img src="docs/images/screens/pro-120/spotify.jpg" alt="The Spotify player on the NSPanel Pro 120" height="200">
<img src="docs/images/screens/pro-gen2/spotify-lists.jpg" alt="Playlists on the NSPanel Pro Gen2" height="200">
<img src="docs/images/screens/pro-gen2/spotify-search.jpg" alt="The search on the NSPanel Pro Gen2" height="200">
</p>

The NSPanel's pages and its web interface are in the [demo](https://bruestel.github.io/ohpanel/demo/): the real
web interface with invented data, the preview working.

## Installation

All panels need **openHAB**, reachable from the panel's network (tested with openHAB 5.1).

### NSPanel (EU and US)

You need a **USB serial adapter with 3.3 V**, a few jumper wires and a small flat screwdriver or another thin tool, for
the first installation only.

1. Take the panel off mains, open it and connect the serial adapter
   ([with photos](docs/install-nspanel.md#connect-the-serial-adapter)).
2. Flash OHpanel in the [browser](https://bruestel.github.io/ohpanel/flash/), or with esptool.
3. Close the panel, switch it on and join its open WiFi `ohpanel-xxxxxx`. On the setup page (`http://192.168.4.1`)
   choose your WiFi.
4. In the web interface: connect openHAB (it is found by itself), then write the display design (about 15 minutes).
5. Build your pages in the web interface, with the preview beside them.

Every step, the files for each panel and what to do when something goes wrong: **[Installation: NSPanel](docs/install-nspanel.md)**.

### NSPanel Pro

You need nothing but the panel. It stays on the wall, and Sonoff's firmware and the eWeLink app stay on it.

1. On the panel, open **F-Droid**, search for **Termux** and open it.
2. Type `curl https://bruestel.github.io/ohpanel/pro | su`: the panel downloads and installs OHpanel. Or install the APK [from a computer with adb](docs/install-nspanel-pro.md#install-from-a-computer-adb).
3. Choose on the panel whether OHpanel is its interface or runs beside the eWeLink app.
4. In the web interface (`https://<address of the panel>:8443`): set a password, connect openHAB, build your pages.

Every step with pictures, the commands and what is special about each model:
**[Installation: NSPanel Pro](docs/install-nspanel-pro.md)**.

### ESP32-S3-4848S040

You need a **USB-C cable** that carries data and a computer, for the first installation only. The panel stays closed.

1. Connect the panel's USB-C port to the computer.
2. Flash OHpanel in the [browser](https://bruestel.github.io/ohpanel/flash/), or with esptool.
3. Join the panel's open WiFi `ohpanel-xxxxxx` and choose your own on the setup page (`http://192.168.4.1`).
4. In the web interface: connect openHAB, then build your pages. There is no display design to write.

Every step, and connecting relays, a sensor or a speaker: **[ESP32-S3-4848S040](docs/esp32-s3-4848s040.md)**.

## Documentation

- Installation: [NSPanel](docs/install-nspanel.md), [NSPanel Pro](docs/install-nspanel-pro.md) and
  [ESP32-S3-4848S040](docs/esp32-s3-4848s040.md#installation), from the box to the first page
- [Panel configuration](docs/panel-config.md): every page type and option with pictures and examples, and what works on
  which panel
- [openHAB items for the example](docs/openhab-items.md): the items of the example configuration, as an `.items` file
- [Weather codes and icons](docs/weather-codes.md): which icon each code of an openHAB weather add-on shows
- [openHAB's icons on the panel](docs/openhab-icons.md): which icon an item's category shows
- [Development](docs/development.md): building, the layout of the repository, the demo and the screenshots
- NSPanel: [Flashing in detail](docs/flashing-nspanel.md) (what is on the flash, esptool and PlatformIO, migrating),
  [Crash analysis](docs/crash-analysis-nspanel.md) (core dumps)
- ESP32-S3-4848S040: [Connections, relays, sensor, speaker](docs/esp32-s3-4848s040.md)
- NSPanel Pro: [The Android app](android/README.md) (how it runs, building, updates),
  [Inside the NSPanel Pro](docs/nspanel-pro-gen2.md) (its hardware, the eWeLink app, ADB, the relays)

## Credits

The display design is built as code from an empty Nextion project, inspired by the
[NSPanel HA Blueprint](https://github.com/Blackymas/NSPanel_HA_Blueprint). Icons:
[Material Design Icons](https://pictogrammers.com/library/mdi/); weather icons:
[Meteocons](https://github.com/basmilius/weather-icons). The teardown photos of
[blakadder](https://blakadder.com/nspanel-teardown/) show the hardware in detail.

## License

Apache License 2.0, see [LICENSE](LICENSE). Third-party parts and their licences:
[THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md).
