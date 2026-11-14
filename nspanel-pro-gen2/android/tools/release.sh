#!/bin/sh
# Builds OHpanel's release APK, signed with the release key from KeePassXC (tools/release-key.sh made it): taken
# over KeePassXC's browser integration (kpxc-secret.py, KeePassXC running with the database unlocked -- no master
# password asked), into a directory in memory for the build, deleted after it, whatever happens.
#
#   tools/release.sh
# -> app/build/outputs/apk/release/app-release.apk
set -eu
url=https://release-key.ohpanel.invalid
kpxc=${KPXC_SECRET:-kpxc-secret.py}
cd "$(dirname "$0")/.."
dir=$(mktemp -d "${XDG_RUNTIME_DIR:-/dev/shm}/ohpanel-key.XXXXXX")
trap 'rm -rf "$dir"' EXIT INT TERM

# each into a variable first: sh knows no pipefail, a failed fetch in a pipe would go unnoticed
store=$("$kpxc" get --url "$url" --name "OHpanel release keystore" --trigger-unlock)
printf '%s' "$store" | base64 -d > "$dir/ohpanel-release.jks"
unset store
OHPANEL_RELEASE_PASSWORD=$("$kpxc" get --url "$url" --name "OHpanel release password" --trigger-unlock)
OHPANEL_RELEASE_STORE="$dir/ohpanel-release.jks"
export OHPANEL_RELEASE_PASSWORD OHPANEL_RELEASE_STORE
./gradlew -q assembleRelease
apk=app/build/outputs/apk/release/app-release.apk
sdk=$(sed -n 's/^sdk\.dir=//p' local.properties 2>/dev/null); sdk=${sdk:-${ANDROID_HOME:-$HOME/Android/Sdk}}
tools=$(ls -d "$sdk"/build-tools/* 2>/dev/null | sort -V | tail -1)
"$tools/apksigner" verify --print-certs "$apk" 2>/dev/null | grep -i "SHA-256" | head -1 >&2 || true
echo "Built: $apk" >&2
