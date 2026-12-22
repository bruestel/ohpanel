#!/bin/sh
# Makes OHpanel's release key, once, for KeePassXC -- and nowhere else. It writes nothing into the database (a
# database with a second factor would not open for keepassxc-cli anyway): it makes the key in a directory in
# memory and hands its two parts over the clipboard, one after the other, to be pasted into two new entries:
#
#   Title "OHpanel release password"  URL https://release-key.ohpanel.invalid  Password: (paste)
#   Title "OHpanel release keystore"  URL https://release-key.ohpanel.invalid  Password: (paste)
#
# tools/release.sh finds them by that URL over KeePassXC's browser integration. The clipboard is emptied and the
# directory deleted at the end, whatever happens. Keep the database backed up: without the key no update of
# OHpanel can be signed.
#
#   tools/release-key.sh
set -eu
url=https://release-key.ohpanel.invalid
command -v wl-copy >/dev/null || { echo "needs wl-copy (wl-clipboard)" >&2; exit 1; }
dir=$(mktemp -d "${XDG_RUNTIME_DIR:-/dev/shm}/ohpanel-key.XXXXXX")
trap 'wl-copy --clear 2>/dev/null || true; rm -rf "$dir"' EXIT INT TERM

password=$(head -c 24 /dev/urandom | base64 | tr -d '/+=' | cut -c1-30)
keytool -genkeypair -keystore "$dir/ohpanel-release.jks" -storetype PKCS12 -storepass "$password" \
  -alias ohpanel -keyalg EC -groupname secp256r1 -validity 36500 -dname "CN=OHpanel, O=OHpanel" >/dev/null

hand() {   # title, value
  printf '%s' "$2" | wl-copy
  printf '\nIn the clipboard now. In KeePassXC make a new entry:\n  Title:    %s\n  Username: ohpanel\n  URL:      %s\n  Password: paste it (Ctrl+V)\nSave it, then press Enter here. ' "$1" "$url" >&2
  read -r _
}
hand "OHpanel release password" "$password"
hand "OHpanel release keystore" "$(base64 -w0 "$dir/ohpanel-release.jks")"
wl-copy --clear

# what tools/release.sh will get, checked now: both entries, the key in them as made
if command -v "${KPXC_SECRET:-kpxc-secret.py}" >/dev/null; then
  got=$("${KPXC_SECRET:-kpxc-secret.py}" get --url "$url" --name "OHpanel release keystore" | base64 -d | cmp -s - "$dir/ohpanel-release.jks" && echo ok || echo differs)
  pw=$("${KPXC_SECRET:-kpxc-secret.py}" get --url "$url" --name "OHpanel release password" 2>/dev/null || true)
  if [ "$got" = ok ] && [ "$pw" = "$password" ]; then printf '\nChecked over the browser integration: both entries hold the key.\n' >&2
  else printf '\nNot found as made over the browser integration (keystore: %s) -- check the two entries.\n' "$got" >&2; exit 1; fi
fi
keytool -list -keystore "$dir/ohpanel-release.jks" -storepass "$password" -alias ohpanel | grep -iE "SHA-?256|Fingerprint|Fingerabdruck" >&2 || true
echo "Done. Keep the database backed up." >&2
