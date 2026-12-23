# Inside the NSPanel Pro

Notes on the Sonoff NSPanel Pro Gen2 (86 type, two relays), collected on one
panel over ADB and from the decompiled panel app. Firmware 4.5.1 to 4.10.0,
November 2026. Where the first generation differs it says so, from one
NSPanel Pro 120. Nothing here is from Sonoff's documentation; another
firmware may differ.

To install OHpanel see [Installation: NSPanel Pro](install-nspanel-pro.md).

## Hardware and system

| | Gen2 | 120 (first generation) |
|---|---|---|
| SoC | Rockchip RK3326 (`ro.board.platform`), product name `PX30_Android11` | the same, product name `px30_evb` |
| Android | 11 (API 30) | 8.1 (API 27) |
| Display | 480 × 480, density 160 | 750 × 1334, density 240, used lying or upright |
| Sensors | proximity, light, accelerometer (no temperature) | the same |
| Relays | two, GPIO 114 (`relay1 pin`) and 115 (`relay2 pin`) | none (its driver has the files `relay1` to `relay4`, with nothing behind them) |

## ADB

The simplest way on both generations is Termux, which is on the panel from the factory: its commands are in
[Installation: NSPanel Pro](install-nspanel-pro.md#switch-on-adb). The Gen2 has Android 11's wireless
debugging too:

Developer options → **Wireless debugging**. The panel announces itself over
mDNS, on a port that changes:

    adb mdns services          # _adb-tls-connect._tcp  <ip>:<port>
    adb connect <ip>:<port>    # no pairing was needed
    adb tcpip 5555             # then: adb connect <ip>:5555

`adb tcpip` lasts until the next restart. After a restart, and after a
firmware update, wireless debugging is off and has to be switched on again on
the panel.

`adb shell` runs as **root** (`uid=0`, context `u:r:su:s0`, `/system/xbin/su`).

Any app gets root too: SELinux is permissive (`getenforce`), and the AOSP
`su` lets every uid through. Its syntax is AOSP's, `su 0 sh -c '…'` (`su -c`
fails with `invalid uid/gid '-c'`; the 120's older `su` takes both). `su`
alone, the commands typed after it, works on either. `ro.adb.secure` is not set (a userdebug
build), so ADB asks for no authorization: whoever reaches its port is root.

Wireless debugging asks once per access point ("Allow wireless debugging on
this network?", kept as a BSSID in `/data/misc/adb/adb_temp_keys.xml`) and,
here, again after every restart. Without that question: ADB on a fixed port,
as the panel app does it when its device setting `rooted` is true
(`com.coolkit.common.manager.root.RootManager`, at every start):

    setprop service.adb.tcp.port 5555
    settings put global adb_enabled 1
    stop adbd; start adbd

(the app also runs `killall sshd`, stopping Termux's SSH). An app of one's own
can do the same through `su` on a button (the test app does). Neither root
nor ADB caused the boot loops; an app installed over Incremental FS did (see
"Boot loop and factory restore" below).

## The relays

A kernel driver, `st_relay`:

| File | |
|---|---|
| `/sys/class/st_relay/relay1` | channel 1: `0` off, `1` on |
| `/sys/class/st_relay/relay2` | channel 2 |
| `/sys/class/st_relay/mode` | power-on state per channel, comma separated: `0` off, `1` on, `2` as before |

    adb shell 'cat /sys/class/st_relay/relay1'
    adb shell 'echo 1 > /sys/class/st_relay/relay1'

The kernel logs each write (`relay1_value = 0`, `save do, relay1 = 0, relay2 = 1, mode = 0x00`).

### How the panel app does it

`com.eWeLinkControlPanel`, package `com.coolkit.common.manager.hardware`:

- `transform/websocket2command/SwitchesKt` turns each
  `{"outlet": n, "switch": "on"|"off"}` into
  `echo <0|1> > /sys/class/st_relay/relay<n+1>` (outlet 0 is channel 1).
- `HardwareOperatorManager.requestDeviceStatusChange` joins the commands with
  `;` and runs them as root (`CommandUtils.execRootCommand`).
- `relay/RelayController` applies the app's rules first: a lock
  (`lockEnabled`), channels detached from their button (`relaySeparations`),
  an interlock (only one channel on at a time, `applyInterlockPolicy`), and
  pulse mode (`PulseConfig`: a channel switches itself off after `width`).
  It writes `mode` (`writeStartupMode`) and reads it and the channels back
  with `cat` (`readStartupConfigFromSys`, `readOutletStateFromSys`).
- The new state goes out as `sys.relayInfoNotify` on the app's local
  WebSocket (`LocalWebModule`):
  `{"relays": [{"outlet": 0, "separated": false, "switch": "off"}, …]}`.

A write to the files from outside bypasses lock, interlock, pulse and
separation: those exist only in the app.

### Switched through the app, over the internal MQTT broker

The app's Home Assistant sync (`com.coolkit.syncdevicestoha`) listens on the
panel's own broker (Termux's mosquitto, `127.0.0.1:1884`) also without a Home
Assistant broker set up, with the user `app_dev_1` / `12345678` from its own
code (the ACL lets it read and write `#`). A panel update sent there goes the
way a touch on its screen goes (`OperatorUtil.changeDeviceStatus`): its rules
hold, its screen, the cloud, Matter and Home Assistant show it (tried: the
screen followed).

    topic        bridge/system/update/information
    payload      {"switches":[{"outlet":0,"switch":"on"}]}     outlet 0 = relay 1
    MQTT 5, user properties reqSequence (any, unique) and reqClientId
    answer       bridge/system/update-result/information
                 {"switches":[{"outlet":0.0,"switch":"on"}],"received":true}

Without the two user properties its handler fails (a `NullPointerException`
in its log) and nothing switches. The same message takes `screen_state`,
`screen_brightness`, `auto_brightness_state`, `proximity_wake`, `volume`,
`microphone_mute`, `security_mode`, `permit_join`, `restart`
(`NSPanelProUpdateParams`).

`bridge/system/information/read` (`{}`) has it publish the panel's state on
`bridge/system/information` (retained): the switches, screen, brightness,
illuminance, proximity, volume, security mode. It publishes that on request
only: a switch at the panel, in the phone app or by a rule sends nothing on
the broker (tried).

A change is seen in the kernel's log instead: the driver logs every write
(`relay1_value = 1`), whoever made it. OHpanel follows it with `dmesg -w`
(`/dev/kmsg`: each reader its own place, nothing taken from logd) and reads
the files every few seconds besides (`relay/Relays.kt`, `device/nspanelpro/StRelayDriver.kt`).

## Services

| Port | Process | |
|---|---|---|
| 80, 8081, 8082 | `com.eWeLinkControlPanel` | web interface, local API and WebSocket (password protected) |
| 5540 | `com.eWeLinkControlPanel:matterbridge` | Matter |
| 127.0.0.1:1884 | Termux `mosquitto` | broker for the Zigbee bridge only |
| 8022 | Termux `sshd` | |

Of these only ADB (as root, once switched on) and the services above are
reachable from the network, and only from the local network. To narrow them:
switch ADB off when not in use, put the panel in a network of its own with
the router's firewall in front, switch off in the app what is not used, or
restrict the ports on the panel itself with `iptables` (root), set again at
each start by a Termux:Boot script. The last keeps the app untouched.

The Matter bridge (`com.coolkit.matterbridge.service.MatterBridgeService`,
own process) has no switch in the app; the app always starts it and hands it
the device list, the device states and the relays. It can be disabled as a
component (`pm disable com.eWeLinkControlPanel/com.coolkit.matterbridge.service.MatterBridgeService`),
untested: the app binds to it at start. Blocking port 5540 is the gentler
way. Without being commissioned (with the code on the panel) no one controls
the panel through it.

The broker lets in no one anonymously: the users in its ACL are the app's and
the bridge's. The Zigbee bridge ("cube", a Zigbee2MQTT fork run by pm2 under
Termux, `$PREFIX/z2m/bridge-cube`) uses the base topic `zigbee2cube`. A
capture on `lo` while switching the relays showed only keep-alive pings: the
app does not publish a change on its own, but takes commands for the relays
(see "Switched through the app, over the internal MQTT broker").

## Proximity and light

Two sensors, both Android's (`dumpsys sensorservice`; input devices `proximity` and
`lightsensor-level`), readable by any app without root:

| Sensor | Android type | Reports |
|---|---|---|
| Proximity, in front | `TYPE_PROXIMITY`, range 1 | **1 near, 0 far** -- the other way round from Android's rule (near below the range); the eWeLink app reads it so too (`proximity_detect`) |
| Light | `TYPE_LIGHT` | the chip's bare count, which Android calls lux |

The count is no lux, and each generation has another chip (`/sys/bus/i2c/devices/*/name`): in the same light, under a
lamp at 127 lux by a phone, `ls_stk3a5x` (NSPanel Pro 120) counts 1576 and `ls_stk3acx` (Gen2) 8301. The eWeLink app
passes the count on as it is. OHpanel takes 0.08 and 0.0153 lux per count (`sensor/LightScale.kt`): lux values are an
approximation, by daylight the two panels may differ more. The first value after a start can be 10240, no reading.

The proximity chip measures finer than near and far: `/sys/class/st_psensor/psensor_value`, readable without root on
both generations, rises the closer someone is. Its value at rest differs per panel (about 1000 on the 120, 3600 on the
Gen2) and drifts over days. Android's near and far come within 70 ms.

No motion sensor (PIR): the proximity sensor tells someone close to the screen only. The
eWeLink app listens to it to wake the screen (`ProximitySensorManager`, "Wake on approach"),
to the light sensor only with its automatic brightness on; on its broker (`bridge/system/information`)
`illuminance` stays 0.0 while it does not. OHpanel follows both itself (`sensor/PanelSensors.kt`,
`GET /api/v1/sensors`), together with the screen's state: on or off, the backlight
(`/sys/class/backlight/backlight/brightness`, 0..255), Android's automatic brightness and its
`screen_off_timeout`.

The eWeLink app's own screen settings (`LOCAL_SETTING_DISPLAY_INFO` in `plain_config.xml`):
`{"brightness":45, "useAutomatic":false, "autoLockTime":300, "useProximityWake":true,
"useScreenProtection":false, "screenDirection":1}`. Brightness, automatic brightness, wake on
approach and the screen on or off it takes on its broker as the relays (`screen_brightness`,
`auto_brightness_state`, `proximity_wake`, `screen_state`): it sets Android's brightness and keeps
its own (tried). The time until the screen goes off it does not take there, but it follows
Android's `screen_off_timeout`: set with `settings put system screen_off_timeout <ms>`, its
`autoLockTime` changed at once, without a restart (tried). The screen saver neither.

Android 11 keeps the brightness twice, `screen_brightness` (0..255) and
`screen_brightness_float` (0..1, `(n - 1) / 254`). Once, of two changes three seconds apart, the
second moved only the integer: the screen stayed at the first. OHpanel compares them after a
change and sets the float should it be left behind (`sensor/ScreenSettings.kt`).

**OHpanel driving the screen** (`sensor/ScreenKeeper.kt`; by default when OHpanel is the
panel's interface): the eWeLink app's control held still (off never, no wake on approach, no
automatic brightness); letting go changes nothing there, its settings are then set as wanted.
Bright while in use, dimmed after a while without a touch, off at night, bright again when the
night ends. A touch is read raw from the touch controller (`cat /dev/input/event1`, as root;
`getevent` buffers its text into a pipe and the touch is seen late): it reports also with the
screen asleep, and Android wakes on it by itself (tried). Off and on with Android's `SLEEP` and
`WAKEUP` keys; the brightness written through Android's API (`WRITE_SETTINGS`, the app op given
as root), as the eWeLink app maps 1..100 to 0..255 (`round(10 + 2.45 n)`: 45 -> 120, 55 -> 145,
60 -> 157). A touch or someone coming close brightens at once (about a quarter second from the
touch until the backlight is bright, Android ramping the last part), dimming and a change by the
light fade over half a second. The proximity sensor fires every few seconds with someone moving
nearby: as a touch it would keep the screen from dimming, so that is a choice
(`wake_on_approach`, on by default). By the light, the level that has held 3 s on a log scale from 10 to 2000.

## Temperature

The panel has no room sensor: Android lists none, and the app reads no
temperature from a driver. The only temperature it reads is the CPU's,
`/sys/class/thermal/thermal_zone0/temp` (`SystemSettingManager`, for the
system information).

The room temperature on the screen comes from another device: the setting
`humitureSourceDeviceid` names it (a Zigbee sensor such as the SNZB-02), and
the app passes its readings (`Humiture`: `temperatureC`, `temperatureF`,
`humidity`) to the interface as `humitureSourceNotify`
(`com.coolkit.localweb.web.modules.sys`).

## Zigbee

    panel app ── MQTT tcp://127.0.0.1:1884 ── mosquitto (Termux) ── "cube" (Zigbee2MQTT fork, Node/pm2) ── Zigbee radio

The app (`com.coolkit.zigbee.ZigbeeManager`) never talks to the radio; it
talks to the bridge over the local broker. Topics from the app:

| Topic | |
|---|---|
| `zigbee/device/<id>/…` | the devices |
| `zigbee/system/pair`, `…/pairing`, `…/paired`, `…/unpair`, `…/discover`, `…/discovered` | pairing |
| `zigbee/system/network-role/switch`, `…/network-role/information` | coordinator or router |
| `zigbee/system/transmit-power-update`, `…/availability`, `…/tz-update` | network |
| `zigbee/homeassistant/device-list/…`, `zigbee/homeassistant/mqtt/…` | the Home Assistant sync below |
| `bridge/system/information/read`, `bridge/system/audio/…` | the bridge itself |

The bridge's own base topic is `zigbee2cube`.

## Sync to Home Assistant

The interface's "Sync to Home Assistant" (`com.coolkit.syncdevicestoha`)
connects to an outside MQTT broker (`HAMQTTBrokerConfig`: host, port,
username, password, optional TLS) and finds Home Assistant over mDNS
(`_home-assistant._tcp`). The app hands the broker settings and the device
list to the bridge on the local broker (`zigbee/homeassistant/…`, client
`coolkit_ha_mqtt`); the bridge publishes. Besides the Zigbee devices it
publishes the panel itself (`NSPanelProUpdateParams`):

`switches` (the relays), `screen_state`, `screen_brightness`,
`auto_brightness_state`, `proximity_wake`, `volume`, `microphone_mute`,
`security_mode`, `permit_join`, `restart`

This goes through the app, so its rules for the relays (lock, interlock,
pulse) hold. Which topics and which discovery format the bridge uses on the
outside broker is not checked yet; that is in the bridge's code on the panel
(`$PREFIX/z2m/bridge-cube`), not in the app.

## Open API (port 8081)

A Ktor server in the app (`com.coolkit.openserver.KtorServer`, `0.0.0.0:8081`).
Route groups: `/open-api/v1/rest/…` (bridge, hardware: `speaker`, `reboot`,
screen `brightness`/`display`/`wake-up`, thermostats), `/open-api/…/sse`
(events), `/audio` (`/upload_system_audio`, `/v2/upload|rename|delete/{id}`),
`/theme` (wallpaper, screen saver images), `/home-assistant`,
`/mqtt-tls-certificate`, `/zeroconf/{path...}`, and `/api/status`,
`/api/upload`, `/api/download/{fileName}`, `/api/files`.

### Authentication

Every request carries `Authorization: Bearer <token>`. `RequestValidator`
(`assertUniversalRequest` -> `getToken` -> `UtilsKt.verifyToken`) only checks
whether that token is in a stored set: `OpenAiDataManager.getTokenMap()`,
persisted in SecureConfig under `STORAGE_OPEN_API_DB`. No per-device apikey, no
signature.

A token is minted by the bridge endpoint (`getBridgeAccessToken`), but only
while a short pairing window is open, and that window can only be opened
**physically on the panel**: Settings -> **About**, then tap the **device ID /
name** field **7 times** (`AboutSettingFragment`, `clickCount == 7` ->
`BridgeKt.startTokenTime()`). That opens a **300-second** window
(`DelayKt.delay(300000L)`, toast `OPEN_API_TOKEN_LIMIT`). Within it a client may
fetch **one token per source IP** (`IP_TOKEN_MAP`); the token is a random UUID
(`Uuid.random()`), saved to SecureConfig and then valid permanently. Outside the
window: `ResponseData(..., "not pressed or pressed over 5 min.")`. So to use the
API from a PC/openHAB you tap the ID 7x, grab a token inside 5 minutes, and
hard-code it.

### Relay route

`/zeroconf/{path...}` -> `KtorRoutingKt$ktorRouting$9$1` joins the path and calls
`RelayControlManager.controlRelay(context, path, call)`. Body is the eWeLink LAN
protocol JSON: `{sequence, selfApikey, data:{switches:[{outlet, switch}]}}`
(`outlet` 0-based: 0 = channel 1; `switch` `"on"`/`"off"`). **`selfApikey` is
not validated** -- it is read from the body and passed straight through as a map
entry, never compared to the panel's real apikey; the Bearer token is the only
gate, so `selfApikey` may be any dummy value. `controlRelay` ->
`OperatorUtil.changeDeviceStatus(context, StaticDataManager.getDeviceID(), data,
ControlSource.WebSocket, {sequence, selfApikey})` -> (communication-mode branch
for the panel's own device) -> `HardwareOperatorManager.requestDeviceStatusChange`
-> `SwitchesKt` builds `echo 0|1 > /sys/class/st_relay/relayN` run as root. So
the API path, the touch on the display and the cloud/MQTT path all funnel
through the same `HardwareOperatorManager`, and the `RelayController` rules
(lock, interlock, pulse) apply -- unlike a direct `echo` to the sysfs file.

## Web interface password

The password set on the web interface (port 80) is stored in
`/data/data/com.eWeLinkControlPanel/shared_prefs/plain_config.xml` (owner
`system`, mode 660, so reading it needs root), key `LOCAL_WEB_AUTH_TOKEN`, as
JSON: `{"salt":"<32 hex chars>","hash":"<64 hex chars>","passwordVersion":N}`.
(`SecureConfigManager` despite the name is plain SharedPreferences
`plain_config`.)

Hash (`com.coolkit.localweb.utils.AuthUtils`): PBKDF2-HMAC-SHA256, 10000
iterations, 256-bit key, output as lowercase hex. The salt passed to PBKDF2 is
the **UTF-8 bytes of the hex string**, not the decoded 16 bytes. Comparison with
`MessageDigest.isEqual` (constant time). Each password change makes a new salt
and increments `passwordVersion`; the app's JWTs (`AuthManager`, 30 days) carry
that version, so a change invalidates its sessions.

    import hashlib, hmac
    ok = hmac.compare_digest(
        hashlib.pbkdf2_hmac("sha256", pw.encode(), salt.encode(), 10000, 32).hex(),
        stored_hash)

The browser sends the password to the panel AES-encrypted (CryptoJS passphrase
mode) with a fixed key built into the app (`AuthManager.AES_KEY`), which is only
obfuscation, not protection on the wire. `UserStoreManager` also logs the whole
JSON (salt and hash) to logcat (`savePassword:` / `loadSaltAndHash:`).

## The app's stored data

Under `/data/data/com.eWeLinkControlPanel/` (owner `system`, root to read):

- `shared_prefs/plain_config.xml`: the app's settings (`SecureConfigManager`):
  `LOCAL_WEB_AUTH_TOKEN` (web password, above), `LOCAL_SETTING_DISPLAY_INFO`
  (`autoLockTime` 300, `brightness`, `useProximityWake`, ...),
  `LAUNCHABLE_HOME_APP` (the "Home App"), `theme`/`layout2` (start page cards),
  `CURRENT_ZIGBEE_NETWORK_ROLE` (`Repeater`), OTA state, language, time zone,
  weather location. `STORAGE_OPEN_API_DB` is absent until an Open API token was
  ever issued.
- `databases/nspanelpro_database` (Room, WAL): `devices` holds the panel itself
  (`deviceId`, uiid 278, `tags.ck_channel_name` = the relay channel
  names); `apikey`/`secretKey` empty while the panel is bound to no eWeLink
  account. Further tables (scenes, alarms, families, rooms, Matter `fabrics`,
  thermostat_*, security_logs) are empty here.
- `shared_prefs/chip.platform.matterbridge.*`: the Matter bridge's unique id and
  a minimal key-value store, no fabric (not commissioned).
- `files/logs/<date>`: the app's own log (`Logger`), about 1 MB a day; it has
  the HA MQTT settings (empty here) and login results, no password.
  `SysAuthService.setInitialPassword` however writes the **plain new password**
  to logcat (`handle: <password>`, tag of `LocalWebModule`), and
  `UserStoreManager` its salt and hash; logcat is a ring buffer, gone after a
  restart.

## Models, name and clock

**Telling the models apart.** Android names them all alike (`ro.product.model`
`PX30_Android11`, manufacturer `rockchip`); only the eWeLink app knows its model: it is built
per model with the UIID fixed (`VersionUtils.getCurrentVersion()`: `Sonoff_195`,
`Sonoff_228`, `Sonoff_278`), and its database has the panel itself as the device of type
`device` in `devices` (`/data/data/com.eWeLinkControlPanel/databases/nspanelpro_database`, Room,
WAL), also without an eWeLink account: `uiId` 278, `productModel` `SN-RK3326S-NSP86PR-01(278)`,
`name` "NSPanel Pro Relay", `brandName` SONOFF here.

OHpanel takes name and generation from that UIID alone (`device/nspanelpro/PanelModel.kt`,
`PanelNames`): read once per start of the app, read only, as root in init's mount namespace
(`nsenter -t 1 -m`; an app's own `su` sees only its own `/data/data` on Android 11) with the
system's `/system/bin/sqlite3`. Once read, the UIID is kept in OHpanel's settings, so the name
stays should the eWeLink app's data go. Another UIID is shown as "Unknown (UIID n, product
model)", none at all as "Unknown". `devices.name` comes from the eWeLink cloud and can be renamed
there: the product model is what tells. What the panel has (the relays in `/sys/class/st_relay`,
the proximity sensor, the display) is measured and decides what OHpanel offers, not the name.

| UIID | Model | Android | Has | Source |
|---|---|---|---|---|
| 195 | NSPanel Pro (Gen1, 86 box, 480x480) | 8.1 (API 27) | no relays, square screen | eWeLink app build `Sonoff_195` |
| 228 | NSPanel Pro 120 (Gen1) | 8.1 (API 27) | no relays, screen not square, proximity sensor, 2 GB | build `Sonoff_228`; its database on the panel (`SN-RK3326S-NSPP-01(228)`) |
| 278 | NSPanel Pro Gen2 ("NSPanel Pro Relay") | 11 | two relays, proximity sensor, 2 GB | build `Sonoff_278`; its database on the panel |
| 203 | Coolkit_203, likely the Chinese version (not mapped) | ? | ? | unconfirmed: build, project and resource names in the eWeLink app 4.10.0 only |
| 219 | Coolkit_219, "eWeLink Smart Panel" (not mapped) | ? | ? | unconfirmed: as above |
| 229 | Midea_229, Midea's panel (not mapped) | ? | ? | unconfirmed: as above |
| 223 | CAST, a tablet, no panel (not mapped) | ? | ? | unconfirmed: as above |

Gen1 stays on Android 8.1 by Sonoff's support and community reports (4.x firmware
changes the app and ROM layer, not the Android base); the eWeLink app 4.10.0 has
`minSdkVersion 27`, the same app for both. Checked on a 120 (8.1.0, API 27), not
on an 86 of the first generation.

**Turning the screen (the 120).** The eWeLink app's screen direction (Display; hidden on the 4 inch
panels) calls the firmware's `smatek` service, `SmatekManager.setRotation("0")` upright, `("90")` across
(`getSystemService("smatek")`; any app may, it asks for no permission), and at each of its starts again with
the direction the screen has. On Android 8.1 (read from the 120's `services.vdex`) the service writes
`{smatekandroidrotation=0}` or `=90` into the partition `keypart` for the bootloader, which passes it on as
`ro.sf.hwrotation` at the next start, and locks Android's rotation (`freezeRotation`) counted from that
property: across, upright is `user_rotation` 3. On the Gen2's Android 11 it only locks the rotation.
OHpanel turns the panel the same way (Settings, Device; `system/Orientation.kt`).

**Hostname.** `/vendor/build.prop` sets `net.hostname=smart` at every boot (the vendor
partition is under dm-verity, not to be edited). The DHCP client sends `net.hostname`:
after `setprop net.hostname <name>` (root) and the WiFi joining again
(`cmd wifi set-wifi-enabled disabled; ...enabled`), the router has the new name (tried:
its DNS answered `<name>.localdomain`). It holds until the next boot, so an app sets it
at every start. mDNS: Android answers for `Android-2.local`; the eWeLink app announces
`nspanelpro.local`, `nspanelpro-<deviceid>.local` and, from 4.10.0, a custom name
(`CustomDomainMdnsManager`: its own jmDNS responder, `JmDNS.create(ip, name)`), not the
system's hostname.

**Timezone.** `cmd alarm set-timezone <Olson id>` (root), which tells every app; the
eWeLink app sets `persist.sys.timezone` only when its own menu changes it, not at a start.

**Time server.** `Settings.Global ntp_server`, unset: Android's built-in one,
`ntp1.aliyun.com`. Set with `settings put global ntp_server <host>` (root, or
WRITE_SECURE_SETTINGS). Android asks it at its next sync: once a day
(`dumpsys network_time_update_service`: PollingInterval 1 d) and after a restart;
switching the automatic time off and on does not make it ask sooner.
Android takes one server only (no list, no server from DHCP option 42). OHpanel sets
`pool.ntp.org` (the ESP32 firmware's fallback) at every start unless one is entered on its
Device page, which then takes its place. Both the timezone (`persist.sys.timezone`) and
`ntp_server` (settings database) survive a restart; a factory restore resets them.

## Audio

Played and recorded by the app, controlled through the Home Assistant sync:
the bridge passes `bridge/system/audio/update/information` to the app, which
answers on `bridge/system/audio/state/updated` and
`bridge/system/audio/information/read`.

- **Speaker** (`SpeakerManager`, ExoPlayer): `action` (play, `stop`),
  `selected_file` (a file on the panel) or `audio_address` (any URL, shown as
  "External Audio"), `play_mode`, `play_duration`. Reports `Preparing`,
  `Playing`, `Stopped`, `play_percent` every 2 s, `play_error`.
- **Microphone** (`MicrophoneManager`, `AudioRecord`): WAV,
  `rec_yyyyMMdd_HHmmss.wav`, at most 60 s and 10 recordings, not while
  `microphone_mute`; `file` → `delete` removes one. Recording and playing
  later, no live audio.
- Files are uploaded over the Open API (`/audio/…`).

## Proximity sensor

The panel has no motion sensor (no PIR, no radar). The proximity sensor
(Android type 8) knows near and far, a few centimetres in front of the panel.

The app (`com.coolkit.common.manager.proximity.ProximitySensorManager`) sets
it up when it starts (`AppLauncher`), not in a screen of its own, so it runs
while the app runs in the background. On "near", with "proximity wake" on
(`useProximityWake`), it sends `input keyevent 224` (wake up), which wakes the
panel whatever app is in front. It switches the screen off with
`input keyevent 26`.

An app of one's own reads it without a permission
(`SensorManager.getDefaultSensor(Sensor.TYPE_PROXIMITY)`, near when
`values[0] > 0`: this driver says 1 for near, 0 for far); the app's own proximity wake is then best
switched off.

## A launcher of one's own

The app is meant to stay as the home app and to hand over to another one:

- At each boot (`BootReceiver`, `BOOT_COMPLETED`) it checks the system's home
  app. If it is another app, it keeps that app's name as
  `LAUNCHABLE_HOME_APP`, makes itself the home app again
  (`forceSetSystemHomeApp`) and starts itself (`launchMyApp`). Only its
  `MainActivity` starts the services (`AppLauncher.startApp`): the web
  servers, Matter, Zigbee, the Home Assistant sync, the Termux guard.
- Its settings choose the app to start (`LaunchAppSelectFragment`); the home
  and back keys go to it (`SystemKeyEventListener`). Switching to it, the app
  sets the screen not always on (`setScreenAlwaysOn(false)`) and starts its
  timeout anew (`BackButtonService`).

The choice lists every installed app that is not a system app
(`(flags & FLAG_SYSTEM) == 0`), plus the app itself, and starts it with
`getLaunchIntentForPackage`. So the "launcher" is an ordinary app: an
activity with `MAIN`/`LAUNCHER`, installed with `adb install` (not copied to
`/system`, which would make it a system app and leave it out). It needs no
`CATEGORY_HOME`, and better has none: chosen as the system's home app, it is
replaced again at the next boot.

So a launcher of one's own is chosen there, and everything the app does goes
on in the background. Its relays can be switched by the launcher directly
(root, `su 0 sh -c 'echo 1 > /sys/class/st_relay/relay1'`), but the app does not
read the files on its own: its interface, the cloud and the Home Assistant
sync keep showing the old state until the app switches again, and its lock,
interlock and pulse do not apply. Through the Open API they would.

Disabling the app instead (`pm disable-user com.eWeLinkControlPanel`) takes
all of it away: the web servers, Matter, the Home Assistant sync, the Zigbee
interface and the relay rules. Termux and its services (mosquitto, the
bridge, sshd) are started by Termux:Boot and should go on; not tried.

Tried with a test app (`android/test-launcher`, firmware 4.6.0):
chosen under the app's "Home App" setting, it comes up after a restart in
place of the app's interface, full screen, with none of the app's menu over
it. Still to be tried: proximity wake with it in front, and the screen
switching off after the timeout while one taps in it.

### Boot loop and factory restore

Three times, a restart after installing the test app ended in a boot loop
(boot animation, then a restart after ~15 s) and then the factory restore
("Installing system update", from `/smatekback/update.zip`, back to firmware
4.5.1, apps gone). Cause, from the kernel's crash dump in pstore
(`/sys/fs/pstore/dmesg-ramoops-0`, survives a restart):

    Unable to handle kernel access to user memory ... at virtual address 0000000000000010
    Call trace: incfs_kill_sb <- deactivate_locked_super <- incfs_mount_fs <- ... __arm64_sys_mount
    Kernel panic - not syncing: Fatal exception
    (path in the registers: /data/incremental/MT_data_app_vmdl109/backing_store)

`apksigner` writes a v4 signature (`.idsig`) next to the APK by default; with
it, `adb install` (platform-tools 30+) installs **incrementally**: the app is
streamed and backed by an Incremental FS mount under `/data/incremental/`.
At every boot the system mounts it again, and this kernel (4.19.232) panics in
`incfs_kill_sb` when that mount fails: a kernel panic about 15 s into every
boot, a boot loop. Root, ADB and `adb_wifi_enabled` had nothing to do with it.

So: never install incrementally on this panel. `build.sh` signs with
`--v4-signing-enabled false` and removes any `.idsig`; installing other APKs,
use `adb install --no-incremental`.

The restore itself is the boot counter: early in each boot the kernel writes
`user_reboot_count` (+1) to `/dev/vendor_storage`; init runs
`clean_vendor_storage`, which reads it, sleeps 30 s and writes 0 (logcat tag
`clean_vendor_storage`: `read user_reboot_count: 2`, `sleep time = 30(s)`,
`write user_reboot_count: 0`). A boot that dies before those 30 s leaves the
count up; at 5 (`user_reboot_count write 5` in the crash dump) the bootloader
starts recovery, which restores the factory image: `update.zip` (about 1 GB, a full
image) in the partition `stback`, on the 120 too. This is also the documented
"switch it off 5 times during the logo" reset
([step by step](install-nspanel-pro.md#restore-sonoffs-firmware)). Running `clean_vendor_storage 0
0` by hand also writes 0, so it is no read-only check. `SmatekService`
(services.jar) resets the counter on the broadcast
`com.smatek.apk.runing.normal`; nothing in the eWeLink app sends it.

A clean restart is online after about 30 s, the app's API after about 40 s.

## Installed apps

No user apps. Besides Android:

| Package | |
|---|---|
| `com.eWeLinkControlPanel` | the panel's interface and home launcher |
| `com.eWeLinkNSPro.dev` | factory app |
| `com.smatek.test` | factory test (display, touch, Wi-Fi, Bluetooth, Zigbee, relays, sound, light sensor, microphone, burn-in); starts itself at boot |
| `com.smatek.devicestoragemonitor` | storage monitor |
| `com.rockchip.devicetest`, `com.cghs.stresstest` | burn-in and stress test |
| `android.rockchip.update.service` | firmware updates (new in 4.6.0) |
| `android.rk.RockVideoPlayer`, `com.android.rk` | video player, file manager |
| `com.termux`, `com.termux.boot` | Termux and its boot hook (they run mosquitto, the Zigbee bridge and sshd) |
| `org.fdroid.fdroid`, `acr.browser.barebones` | F-Droid, Lightning browser |

The factory test covers the screen after a restart. To keep it from starting:

    adb shell pm disable-user --user 0 com.smatek.test    # back: pm enable com.smatek.test

The coordinates across the top of the screen are Android's **Pointer
location** (developer options): `settings put system pointer_location 0`.

## Projects around it

Most of them were made for the first NSPanel Pro (PX30, Android 8.1, no
relays):

- [ha-paneld](https://community.home-assistant.io/t/ha-paneld-make-any-in-wall-android-panel-a-great-dashboard-for-home-assistant-free-open-source/1013158):
  screen, sensors, buttons and relays of Android wall panels to Home
  Assistant over MQTT discovery; needs root; has an NSPanel Pro profile.
- [NSPanel Pro Tools](https://github.com/seaky/nspanel_pro_tools_apk):
  proximity and light sensor over MQTT, wake on approach (first generation).
- [blakadder: NSPanel Pro secrets](https://blakadder.com/nspanel-pro-secrets/):
  launchers, disabling packages, SSH, and a recovery: switch on, switch off at
  the Sonoff logo, five times, and the panel goes back to the firmware of its
  recovery partition.
- [CNX Software's review](https://cnx-software.com/2026/07/02/sonoff-nspanel-pro-gen2-review-ewelink-home-assistant/)
  of the Gen2 (RK3326-S, Home Assistant Companion app from F-Droid).
