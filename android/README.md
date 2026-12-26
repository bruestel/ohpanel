# OHpanel for the NSPanel Pro (Android)

OHpanel as an Android app for the Sonoff NSPanel Pro: the Gen2 (Android 11, 480 x 480) and the first generation
(Android 8.1; tested on the 120, 1334 x 750, lying and upright). A program of its own, not the ESP32 firmware's code: it
takes the same panel configuration, draws the same pages and has a web interface that looks and works like the
firmware's.

- **To install it:** [Installation: NSPanel Pro](../docs/install-nspanel-pro.md)
- **The Spotify page:** [what it does](../docs/panel-config.md#spotify), [setting it up](../docs/install-nspanel-pro.md#spotify)
- **What it does otherwise than the ESP32:** [Panel configuration, NSPanel Pro](../docs/panel-config.md#nspanel-pro)
- **The panel itself:** [Inside the NSPanel Pro](../docs/nspanel-pro-gen2.md)

The web interface:

- **Status**: device, relays (Gen2 only), network, security, the services beside OHpanel
- **Panel**: the pages and the home screen, with the preview drawn by the panel itself
- **Settings → openHAB**: as the ESP32's page: openHAB in the network (mDNS, each server's https and certificate
  checked), the address, no login or an API token (kept encrypted with a key in Android's keystore), for https the
  public CAs, a CA of one's own or a self-signed certificate (its PEM kept by OHpanel, nothing installed in Android)
  or no check, the host name check; Test connection, https offered where openHAB answers so too. The status page
  says whether it answers
- **Settings → Device**: the name (mDNS, `<name>.local`; the hostname the router sees is the firmware's), timezone and
  time server, on the 120 lying or upright
- **Settings → Security**: password protection (HTTP basic auth, as the ESP32's), https with the
  panel's own CA or yours, an own server certificate, "Always use https", more names
- **Settings → Spotify**: the household's own Spotify app (its client ID), the accounts logged in with it and the playlists
  shown beside their own (Spotify's once played, any by its link); the login
  comes back over `site/spotify`, the tokens stay on the panel (encrypted as openHAB's, not in a backup)
- **Settings → Android**: how OHpanel runs (below), ADB over the network (off unless switched on, port
  settable), the eWeLink app's Home App, its start screen, the one back button, the rules of the Gen2's relays, the apps
  on the panel to start and stop, others installed from an APK (`system/AppInstall.kt`) and uninstalled
- **Settings → Firmware** and **Maintenance**: updates (below), backup and restore, restart, reset
- **Diagnostics**: the log, crashes

## How OHpanel runs

Chosen once after the install, on the panel's screen or in the web interface (every page asks until then;
`POST /api/v1/android/mode {"mode": ...}`):

| | `interface` | `beside` | `custom` |
|---|---|---|---|
| the eWeLink app's Home App | OHpanel | the eWeLink app | as set |
| its start screen | black with OHpanel's logo | its own | as set |
| the back button | OHpanel's, over other apps | the eWeLink app's | as set |

Until chosen OHpanel changes nothing of the eWeLink app's and shows no back button. Chosen, the parts are set again
at every start. With `custom` the Home app, the start screen and the back button show in the same card, each set alone
(starting from how they are as it is chosen) and applied together by its Save, in one restart of the eWeLink app
(`POST /api/v1/android/custom {"home", "start_screen", "back"}`); the other two modes set them all. There is one back button at a time, never two: OHpanel's, the eWeLink
app's or none. The eWeLink app's, switched on in it while another is chosen, is
switched off again.

## Layout

| Path | What |
|---|---|
| `app/` | the app: Kotlin, the screen in Jetpack Compose |
| `app/src/main/kotlin/.../screen/` | the pages as the panel shows them |
| `app/src/main/kotlin/.../web/` | the web server (Ktor on Netty), its routes |
| `app/src/main/kotlin/.../tls/` | the panel's CA and server certificate (the ESP32's `Tls.cpp`) |
| `app/src/main/kotlin/.../auth/` | the password protection (the ESP32's) |
| `app/src/main/kotlin/.../settings/` | name, timezone, time server |
| `app/src/main/kotlin/.../system/` | what `/api/v1/info` reports; ADB, apps, root |
| `app/src/main/kotlin/.../device/` | what differs by the device, chosen by the hardware found (`Device.kt`); `nspanelpro/`: the relays' driver, all about the eWeLink app, the models |
| `app/src/main/kotlin/.../spotify/` | Spotify: the accounts and their tokens, the library and search (Web API), Sonos and Connect as speakers |
| `app/src/main/kotlin/.../relay/` | the relays for the screen and the web interface, whatever device drives them (`RelayDriver`) |
| `web/` | the web interface: Vue 3, Vite, TypeScript; built into the APK's `assets/www/` |
| `panel-editor/` | the ESP32 page's panel editor, copied (its `sync.sh` shows what changed there since) |
| `tools/make_drawables.py` | the icon and logo as vector drawables from `logo/` (`logo/make.py`) |

## Ports

The usual ones are the eWeLink app's, which keeps running beside this one: 80 (redirected to
its 8082 by iptables), 8080, 8081, 8082. OHpanel takes

- **8443**: https, a certificate from the panel's own CA (made on the first start, restricted to
  local names and private addresses) or yours; issued anew when a name is new and 30 days
  before its end (valid for 90 days, as the ESP32's)
- **8888**: http, the same interface

## Build

Needs a JDK 17+, the Android SDK (`local.properties`: `sdk.dir=...`; the build fetches
platform 37 itself) and Node.js with npm. The web interface is built by the Gradle build
(`npm install`, `npm run build`).

    cd android
    ./gradlew assembleDebug

The web interface alone, against a panel (its API proxied):

    cd web && OHPANEL_PANEL=https://ohpanel-a1b2c3.local:8443 npm run dev

## Version

The version is the ESP32 firmware's, from the same tags (`git describe`, `app/build.gradle.kts`). The build number
(`versionCode`) counts the commits: it alone tells Android and the update which of two builds is newer. Both need the
whole history, not a shallow clone.

## Release

A tag `v<version>` builds, tests and publishes the APK on GitHub, together with the firmware (`release.yml`;
[Development](../docs/development.md#releases)). For that the release key has to be in the repository's secrets, once:

    tools/release-secrets.sh        # KeePassXC -> gh secret set, asks before

Here, the same by hand. A release APK is shrunk by R8 (about 18 MB instead of 53, `app/proguard-rules.pro`) and signed with the
release key, which lives in KeePassXC only: two entries with the URL `https://release-key.ohpanel.invalid`,
"OHpanel release password" and "OHpanel release keystore" (the PKCS#12 keystore, base64, as its password).
`tools/release.sh` takes them over KeePassXC's browser integration (`kpxc-secret.py`, the database unlocked),
into a directory in memory for the build, and deletes them after it:

    tools/release.sh        # -> app/build/outputs/apk/release/app-release.apk

`tools/release-key.sh` made the key, once (it hands its two parts over the clipboard); do not run it again: an
APK signed with another key installs only after OHpanel is uninstalled, its data with it.

Without the release key: `./gradlew assembleMinified`, the same build signed with your own debug key
(`app/build/outputs/apk/minified/app-minified.apk`). This is what the
[installation guide](../docs/install-nspanel-pro.md#get-the-apk) uses.

## Update

Settings > Firmware, *Check for updates*, looks on GitHub for a newer release (`web/src/updates.ts`; the files: `tools/pages_updates.py`) and
installs it. While developing, the next release build goes there as a file or over the API, as the ESP32's firmware
update -- no adb, no uninstall, the data kept:

    curl -u user:password --data-binary @app/build/outputs/apk/release/app-release.apk \
        https://<panel>:8443/api/v1/ota          # ?downgrade=1 for an older one

The panel checks it (OHpanel's package, signed with the same key, not older), installs it as root and starts the
app again; `GET /api/v1/ota/status` tells the outcome, an open page loads the new version by itself.

To try the look on GitHub without a release: `VITE_UPDATES=http://localhost:8099/ npm run dev` in `web`, with an
`update.json` of one's own there.

## Install

For the panel's owner: [Installation: NSPanel Pro](../docs/install-nspanel-pro.md). While developing, a debug build:

    adb install --no-incremental -r app/build/outputs/apk/debug/app-debug.apk
    # the WiFi's name needs the location permission; there is no one to ask on the panel
    adb shell pm grant net.bruestel.ohpanel android.permission.ACCESS_FINE_LOCATION
    adb shell am start -n net.bruestel.ohpanel/.MainActivity

**Always with `--no-incremental`.** An incremental install (adb's default when an APK has a v4 signature) leaves an
Incremental FS mount that the Gen2's kernel panics on at every boot: a boot loop, and after five of them the panel
restores its factory firmware ([Boot loop and factory restore](../docs/nspanel-pro-gen2.md#boot-loop-and-factory-restore)).

A release build is compiled in full on its first start (`SelfCompile.kt`), a few minutes. While developing, an empty file
`/data/local/tmp/ohpanel-no-compile` on the panel skips that. OHpanel then runs noticeably slower, so remove
the file before measuring anything.

To have the panel start it instead of its own interface: choose "As the panel's interface" on its screen or in
the web interface (or only the Home app: Settings → Android, or the eWeLink app's settings, "Home App"). The web server runs as a foreground service, also started
at boot.

ADB over the network is off unless switched on under Settings → Android; on, OHpanel keeps it on
(the eWeLink app switches it off at each of its starts unless "rooted"). With OHpanel as the Home App
the eWeLink settings, where wireless debugging is switched on, are out of reach: switch ADB on in
OHpanel before.
