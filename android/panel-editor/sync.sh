#!/bin/sh
# What changed in the ESP32's web page (esp32/www/index.html) since this copy was taken from it (ESP32_BASE): to carry
# over by hand, then ESP32_BASE set to the commit carried over to (sync.sh --done).
#   panel-editor/sync.sh            the diff since the base
#   panel-editor/sync.sh --log      the commits since it
#   panel-editor/sync.sh --done     the base moved to the newest commit of esp32/www/index.html
cd "$(dirname "$0")" || exit 1
base=$(cat ESP32_BASE)
root=$(git rev-parse --show-toplevel)
page="esp32/www/index.html www/index.html"   # the second: where it was before esp32/
case "$1" in
  --log) git -C "$root" log --oneline "$base"..HEAD -- $page ;;
  --done) git -C "$root" log -1 --format=%H -- $page > ESP32_BASE; echo "base: $(cat ESP32_BASE)" ;;
  *) git -C "$root" diff -M "$base"..HEAD -- $page ;;
esac
