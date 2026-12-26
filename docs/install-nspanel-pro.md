# Installation: NSPanel Pro

OHpanel on the Sonoff NSPanel Pro is an Android app. Nothing is opened, soldered or flashed: the panel stays on the
wall, its own firmware and the eWeLink app stay on it, and OHpanel can be taken off again.

For the NSPanel without "Pro" (EU and US, with an ESP32) see [Installation: NSPanel](install-nspanel.md).

> [!IMPORTANT]
> OHpanel for the NSPanel Pro is **experimental**: it runs, but changes often.

**Contents:** [Which panel](#which-panel) · [What you need](#what-you-need) ·
[1. Install OHpanel](#1-install-ohpanel) · [2. Choose how it runs](#2-choose-how-it-runs) ·
[3. Open the web interface](#3-open-the-web-interface) · [4. Connect openHAB](#4-connect-openhab) · [Spotify](#spotify) · [Other apps](#other-apps) ·
Your model: [Gen2](#nspanel-pro-gen2), [120](#nspanel-pro-120), [86](#nspanel-pro-86-first-generation) ·
[Updates](#updates) · [Install from a computer (ADB)](#install-from-a-computer-adb) ·
[Back to the eWeLink app](#back-to-the-ewelink-app) · [Restore Sonoff's firmware](#restore-sonoffs-firmware) ·
[When something goes wrong](#when-something-goes-wrong)

## Which panel

| Panel | Screen | Android | Relays | Status |
|---|---|---|---|---|
| [NSPanel Pro Gen2](#nspanel-pro-gen2) (86 type) | square, 480 x 480 | 11 | two | experimental, tested |
| [NSPanel Pro 120](#nspanel-pro-120) (first generation) | wide or upright, 1334 x 750 | 8.1 | none | experimental, tested |
| [NSPanel Pro 86](#nspanel-pro-86-first-generation) (first generation) | square, 480 x 480 | 8.1 | none | not tested |

Steps 1 to 4 are the same for all of them; what is special about each is in its own section below.

## What you need

- the panel, set up with Sonoff's own firmware and in your WiFi (tested with the eWeLink app 4.11.0 on it),
  the internet reachable from it for the installation
- **openHAB**, reachable from the panel's network

## 1. Install OHpanel

The panel installs OHpanel by itself, with one line typed on its screen. No computer is needed. Everything for it is on
the panel from the factory: the app store **F-Droid** and the terminal **Termux**.

1. Open **F-Droid**, a tile on the eWeLink app's own pages.
2. Tap the green magnifier, search for **termux** and choose **Termux**, "Terminal emulator with packages". Its add-ons
   (Termux:API and others) come first, so scroll down. The right one has no download arrow: it is installed already.
   The first time, F-Droid needs a minute to load its list.
3. Tap **Open**.
4. Type in Termux, then Enter:

       curl https://bruestel.github.io/ohpanel/pro | su

   Type `https` too: only then is the connection secure. The `|` is on the keyboard's second page of signs (**?123**,
   then **=\<**).

| | |
|---|---|
| ![The eWeLink app's page with the F-Droid tile](images/nspanel-pro/adb-1-fdroid.png) | ![F-Droid: the search results for termux](images/nspanel-pro/adb-2-search.png) |
| **1.** F-Droid, a tile of the eWeLink app (here in German) | **2.** Termux among the results, without a download arrow |
| ![F-Droid: Termux with the button Open](images/nspanel-pro/adb-3-open.png) | ![Termux: the one line](images/nspanel-pro/install-termux.png) |
| **3.** Open | **4.** The one line |

(The dark tab at the left edge is OHpanel's back button. You do not have it yet.)

The panel downloads the latest release, checks it, installs it and starts OHpanel. The first start takes a few minutes:
OHpanel is compiled for the panel once ("Optimizing" on the screen), so that it runs faster. The same happens after each
update.

What the line does: it runs [this script](../site/pro) as root on the panel. ADB stays off. The eWeLink app lists OHpanel
under **Apps** afterwards.

## 2. Choose how it runs

OHpanel asks on the panel's screen, and in its web interface, **How should OHpanel run?**

- **As the panel's interface:** the panel starts with OHpanel. The eWeLink app goes on running behind it.
- **Beside eWeLink:** the eWeLink app stays the panel's interface, OHpanel is one more app on it.
- **Custom** (in the web interface only): the Home app, the start screen and the back button, each set alone.

![The web interface asks how OHpanel is to run](images/nspanel-pro/web-choose.png)

Until you choose, OHpanel changes nothing about the eWeLink app. The eWeLink app restarts once for the choice. You
can change it at any time under **Settings → Android**.

Zigbee and Matter are the eWeLink app's and Sonoff's services. They keep running in both cases.

## 3. Open the web interface

The panel's screen shows the address. In a browser:

- `https://<address of the panel>:8443`. The browser warns, because the panel made the certificate itself.
- `http://<address of the panel>:8888`, without encryption

The usual ports 80 and 8080 to 8082 are the eWeLink app's.

First of all:

- **Settings → Security:** set a password. Until then the web interface is open to everyone in your network,
  and over http it answers only under its address, a name of the home network (`ohpanel.local`) or one added under
  *The panel's names* there: so no web page can reach it through your browser.
- **Settings → Device:** give the panel a name (`ohpanel-kitchen`); it then answers at
  `https://ohpanel-kitchen.local:8443` too.

![Settings, Security: the password protection](images/nspanel-pro/web-password.png)

## 4. Connect openHAB

As on the NSPanel, see [Connect openHAB](install-nspanel.md#connect-openhab): under **Settings → openHAB** choose the server
the panel found or enter its address, enter an API token if your openHAB asks for one, **Test connection**, **Save**.

Then build your pages under **Panel**, see [Your first pages](install-nspanel.md#your-first-pages).

![The Panel page: the preview, drawn by the panel itself](images/nspanel-pro/web-panel.png)

The configuration is the
same as the NSPanel's, and one panel's backup can be restored on the other. What the NSPanel Pro does more or
otherwise, a camera's stream for example: [Panel configuration, NSPanel Pro](panel-config.md#nspanel-pro).

## Spotify

Optional: the [Spotify page](panel-config.md#spotify) plays an account's music on Sonos speakers and Spotify Connect devices, without
openHAB.

<img src="images/screens/pro-120/spotify-lists.jpg" alt="The Spotify page on the NSPanel Pro 120" width="480">

Spotify lets a panel in only with an app of your own. It is made once, for all your panels, and is free; its owner needs Spotify Premium.

1. Open [Spotify's developer dashboard](https://developer.spotify.com/dashboard) and create an app, with **Web API** ticked. Name and
   description are up to you.
2. As its **Redirect URI** enter the address shown under **Settings → Spotify** in the panel's web interface.
3. Under **User Management** add everyone else who should log in, with their Spotify name and e-mail.
4. Copy the app's **client ID** to **Settings → Spotify** and save. The client secret is not needed: leave it at Spotify.
5. **Add an account:** log in at Spotify. It sends you back to the panel over a page of OHpanel, as it accepts no address in a home
   network; that page stores nothing. Repeat this for each account.
6. Under **Panel** add a page of the type **Spotify**, choose its account and, if you like, the speaker it begins with. Open it with a
   tile or a shortcut.

Sonos speakers in the panel's network are found by themselves; one in another network is entered under **Settings → Spotify**. They
play with the Spotify account set up in the Sonos app. **More playlists** there adds any playlist by its link.

The logins stay on the panel, encrypted, and are not in a backup: after a restore on another panel log in there again. Spotify ends each login after 180
days; the page says so two weeks before.

## Other apps

**Settings → Android → Apps** lists the apps on the panel and starts and stops them. **Install an app** below the list puts another one on it, without
ADB: choose its `.apk` or drop it there. The panel looks at it first and shows its name and version, whether it is new or an update, and
why it cannot be installed here, if so (made for a newer Android, for another processor, signed with another key than the
one on the panel, no room). It is installed once you agree.

- **Optimise it afterwards** has Android translate the whole app ahead of time: it starts and runs faster. That takes up to a few minutes, in which the panel is
  slower, and some more room.
- **Android version:** the Gen2 has Android 11, the first generation 8.1. Many apps come in several APKs; a single one is needed, often called *universal*, for
  `arm64-v8a` or `armeabi-v7a`. Bundles (`.apks`, `.xapk`) are not taken. The panel has no Google Play services.
- **Uninstall** removes an app installed besides, its data with it. Those that came with the panel stay.
- A tile or a shortcut starts an app: [`action: app`](panel-config.md#buttons-up-to-12-buttons).

Without a password (**Settings → Security**) anyone in your network can do this too.

## NSPanel Pro Gen2

*86 type, square screen (480 x 480), Android 11, two relays. Tested.*

<img src="images/nspanel-pro/home-gen2.png" alt="The home screen on the NSPanel Pro Gen2" width="320">

- **Relays:** both show as buttons at the bottom of the start page, as the panel has no keys for them. How they look
  and what they do is set under **Panel**. The rules of the eWeLink app (pulse, interlock, power-on state) are under
  **Settings → Android**.
- **ADB without Termux:** Android 11 has **Wireless debugging** in its developer options. It uses a port that changes;
  `adb mdns services` on the computer names it. Termux, as described above, is the simpler way.
- **`su -c '…'` fails** here (`invalid uid/gid '-c'`): type `su` alone and the commands after it.

## NSPanel Pro 120

*First generation, 120 type, 1334 x 750, Android 8.1, no relays. Tested.*

<img src="images/nspanel-pro/home-120.png" alt="The home screen on the NSPanel Pro 120, lying" width="560">

- **Lying or upright:** OHpanel draws both. Turn it under **Settings → Device**, as in the eWeLink app; the setting
  survives a restart.
- **ADB only through Termux:** Android 8.1 has no wireless debugging.
- **No relays:** the buttons on the start page switch openHAB items instead.

## NSPanel Pro 86, first generation

*Square screen (480 x 480), Android 8.1, no relays. **Not tested.***

It has the Android of the 120 and the screen of the Gen2, and OHpanel supports both, so it should run. Nobody has tried
it yet. If you do, please [tell how it went](https://github.com/bruestel/ohpanel/issues): the model as OHpanel names it
(Status), the firmware version and what did not work.

## Updates

**Settings → Firmware → Check for updates** looks for a newer release. **Install** fetches it and hands it to the panel, which
checks it, installs it and starts again with everything it was set up with. ADB is not needed. Your browser needs the
internet for this, the panel does not. **Test builds too** offers the next version before its release.

Without the internet: download `ohpanel-nspanel-pro-<version>.apk` from the
[releases](https://github.com/bruestel/ohpanel/releases), choose it under **Update from a file** on the same page and
**Install**.

An OHpanel you [built yourself](#get-the-apk) takes no release over itself: it is signed with another key.

## Install from a computer (ADB)

The other way, for a panel without internet, an APK you built yourself, or while developing: the APK goes from a computer in
the same network to the panel. You need the panel's IP address, from your router's list of devices.

### Install adb

adb is one small program for the command line, part of Google's platform tools. Android Studio is not needed.

| System | Command |
| :--- | :--- |
| Windows 10, 11 | `winget install Google.PlatformTools` |
| macOS, with [Homebrew](https://brew.sh) | `brew install --cask android-platform-tools` |
| Debian 13, Ubuntu 24.04, Raspberry Pi OS (Debian 13) or newer | `sudo apt install adb` |
| Fedora | `sudo dnf install android-tools` |
| Arch Linux | `sudo pacman -S android-tools` |

Then open a new terminal (on Windows: PowerShell) and check it:

    adb version        # the second line, "Version 37.0.3-...", has to say 30 or more

**Debian 12** has version 29, which is too old: take `adb` from
[bookworm-backports](https://backports.debian.org/Instructions/)
(`sudo apt install -t bookworm-backports adb`) or Google's download.

**Without a package manager:** download Google's
[platform tools](https://developer.android.com/tools/releases/platform-tools) for Windows, macOS or Linux (the Linux
ones are for PCs, not for a Raspberry Pi) and unpack them. Open a terminal in the folder `platform-tools` and write
`./adb` instead of `adb` in the commands below (in PowerShell `.\adb`).

### Get the APK

Download `ohpanel-nspanel-pro-<version>.apk` from the
[latest release](https://github.com/bruestel/ohpanel/releases/latest). It has the version of the NSPanel's firmware and is
the same for all NSPanel Pro models. Releases before 0.29.0 do not have it.

> [!TIP]
> **To build it yourself** you need a JDK 17 or newer, the Android SDK, Node.js with npm, Python with Pillow and NumPy,
> and `rsvg-convert`:
>
>     git clone https://github.com/bruestel/ohpanel.git
>     cd ohpanel/android
>     echo "sdk.dir=/path/to/your/Android/Sdk" > local.properties
>     ./gradlew assembleMinified        # -> app/build/outputs/apk/minified/app-minified.apk
>
> An APK you built is signed with your computer's own key, and Android takes an update only if it is signed with the
> same one. To change to a release's APK later, make a backup (**Settings → Maintenance**), uninstall OHpanel, install the
> release's and restore the backup.

### Switch on ADB

ADB, Android's access for installing apps, is off on the panel.

1. Open **Termux** on the panel, steps 1 to 3 [above](#1-install-ohpanel).
2. Type in Termux, each line followed by Enter:

       su
       setprop service.adb.tcp.port 5555
       settings put global adb_enabled 1
       stop adbd
       start adbd

   `su` makes the lines after it run as root; the panel does not ask for a password. The commands answer nothing. A long
   line moves to the left as you type, its beginning is still there.

3. On the computer, with the panel's address:

       adb connect 192.168.1.50:5555

   `connected to 192.168.1.50:5555` means it works.

![Termux: the five commands](images/nspanel-pro/adb-4-termux.png)

> [!CAUTION]
> The panel asks nobody for permission: while ADB is on, **anyone in your network has full access to the panel**.
> It is meant for the installation only: OHpanel switches it off again when it starts, unless you switch it on in
> OHpanel (**Settings → Android → ADB**). Leave that off unless you need it.

### Install over ADB

    adb -s 192.168.1.50:5555 install --no-incremental -r ohpanel-nspanel-pro-<version>.apk
    adb -s 192.168.1.50:5555 shell pm grant net.bruestel.ohpanel android.permission.ACCESS_FINE_LOCATION
    adb -s 192.168.1.50:5555 shell am start -n net.bruestel.ohpanel/.MainActivity

The second line lets OHpanel show the WiFi's name (Android ties that to the location permission). Run it before the
third: once OHpanel starts, it ends ADB.

> [!CAUTION]
> **Never leave out `--no-incremental`.** On the Gen2 an incremental install, which adb may choose by itself, makes the
> kernel crash at every start. After five of them the panel restores its factory firmware
> ([why](nspanel-pro-gen2.md#boot-loop-and-factory-restore)).

Go on with [step 2](#2-choose-how-it-runs).

## Back to the eWeLink app

1. **Settings → Android:** choose **Beside eWeLink**. The eWeLink app is the panel's interface again.
2. To remove OHpanel too, type in Termux:

       echo pm uninstall net.bruestel.ohpanel | su

   This deletes OHpanel's configuration. Make a backup before if you want to keep it.

## Restore Sonoff's firmware

The last resort, when the panel no longer starts, or neither OHpanel nor the eWeLink app can be reached. The panel keeps
a complete firmware image in a partition of its own, which OHpanel does not touch. It installs that image by itself
after five starts in a row that were cut short. No computer, no download and no opening is needed.

> [!WARNING]
> This **deletes everything on the panel**: OHpanel and its configuration, the eWeLink app's settings, the WiFi login and
> the devices paired with the panel (Zigbee). If the web interface still answers, download a backup first
> (**Settings → Maintenance**).

1. Switch the panel's power off, at the circuit breaker if it is on the wall.
2. Switch it on. As soon as the **Sonoff logo** moves, switch it off again. Do not wait longer than 20 seconds: after about
   30 the panel takes the start for a good one and counts from zero again.
3. Do this **five times** in a row.
4. Switch it on and leave it on. The panel shows that it is installing a system update. **Do not switch it off now.** It
   restarts by itself when it is done.
5. Set the panel up as on the first day, with the eWeLink app. It has the older firmware it was made with, so let it
   update.
6. For OHpanel begin again with [step 1](#1-install-ohpanel), then restore your backup under **Settings → Maintenance**.

If the panel starts as before, the count was interrupted: try again, switching off a little earlier.

| Panel | |
|---|---|
| Gen2 | seen three times: the panel restored itself after five failed starts, back to firmware 4.5.1 |
| 120 | has the same image and the same counter; [an owner reports](https://forum.ewelink.cc/t/nspanelpro-120-stuck-in-startup-loop/208741) that it works, not tried by us |
| 86, first generation | [described for it](https://blakadder.com/nspanel-pro-secrets/), not tried by us |

**If that does not help,** ask [Sonoff's support](https://sonoff.tech/pages/contact). We know of no official firmware
image to download, and of no tested way to write one over USB. Be careful with instructions from forums: a wrong image can
leave the panel without this way back too.

## When something goes wrong

**Termux says "Not installed: ...".** The reason follows it. "No app for the NSPanel Pro": the latest release is one from
before the app. "GitHub was not reached": the panel has no internet, use
[the computer's way](#install-from-a-computer-adb).

**`adb` is not found** ("command not found", "is not recognized"). Open a new terminal after installing it. With Google's
download, run it from its folder as `./adb` (PowerShell: `.\adb`), see [Install adb](#install-adb).

**`adb connect` says "Connection refused".** ADB is off again: the panel was restarted, or OHpanel has started. Repeat
[Switch on ADB](#switch-on-adb).

**`adb connect` runs into a timeout.** The address is wrong, or the computer is in another network than the panel (a
guest network or a VLAN of its own).

**`INSTALL_FAILED_UPDATE_INCOMPATIBLE`.** The OHpanel on the panel is signed with another key. Make a backup, uninstall
it, install the new one, restore the backup.

**The panel restarts again and again after the installation.** That is the incremental install over ADB. After five
starts the panel [restores its factory firmware](#restore-sonoffs-firmware) by itself. Begin again, with
`--no-incremental`.

**OHpanel is the panel's interface, does not start, and ADB is off.** The panel's settings in the eWeLink app on your
phone have a switch for root access ("Rooted"): off and on again, it switches ADB on too, on port 5555 (known from the
app's code, not tried in this case). The last resort:
[restore Sonoff's firmware](#restore-sonoffs-firmware), which deletes everything on the panel.

**The panel does not start any more, or stays at the Sonoff logo.**
[Restore Sonoff's firmware](#restore-sonoffs-firmware).

**Reporting a problem:** [open an issue](https://github.com/bruestel/ohpanel/issues) with the model and the version
(Status), what you did and what happened, and the log from **Diagnostics**.

More about the panel itself, its services and the eWeLink app: [Inside the NSPanel Pro](nspanel-pro-gen2.md).
