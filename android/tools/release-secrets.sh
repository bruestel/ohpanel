#!/bin/sh
# Puts the release key into the repository's secrets on GitHub, once, so that release.yml can sign the APK of a tag:
# OHPANEL_RELEASE_KEYSTORE (the keystore, base64) and OHPANEL_RELEASE_PASSWORD. Taken from KeePassXC as
# tools/release.sh does and handed to gh over a pipe: never shown, never in a file or a command's arguments.
#
# From then on whoever may push a workflow to the repository can sign with this key. Run it yourself, knowing that.
#
#   tools/release-secrets.sh [owner/repo]
set -eu
repo=${1:-bruestel/ohpanel}
url=https://release-key.ohpanel.invalid
kpxc=${KPXC_SECRET:-kpxc-secret.py}
printf 'Put the release key into the secrets of github.com/%s? [y/N] ' "$repo"
read -r yes
[ "$yes" = y ] || { echo "Nothing done."; exit 1; }
# each into a variable first: sh knows no pipefail, a failed fetch in a pipe would store an empty secret
store=$("$kpxc" get --url "$url" --name "OHpanel release keystore" --trigger-unlock)
password=$("$kpxc" get --url "$url" --name "OHpanel release password" --trigger-unlock)
[ -n "$store" ] && [ -n "$password" ] || { echo "KeePassXC gave no key." >&2; exit 1; }
printf '%s' "$store" | gh secret set OHPANEL_RELEASE_KEYSTORE --repo "$repo"
printf '%s' "$password" | gh secret set OHPANEL_RELEASE_PASSWORD --repo "$repo"
gh secret list --repo "$repo"
