#!/bin/sh
# What changed in the ESP32's web page (www/index.html) since this copy was taken from it (ESP32_BASE): to carry
# over by hand, then ESP32_BASE set to the commit carried over to (sync.sh --done).
#   panel-editor/sync.sh            the diff since the base
#   panel-editor/sync.sh --log      the commits since it
#   panel-editor/sync.sh --done     the base moved to the newest commit of www/index.html
cd "$(dirname "$0")" || exit 1
base=$(cat ESP32_BASE)
root=$(git rev-parse --show-toplevel)
case "$1" in
  --log) git -C "$root" log --oneline "$base"..HEAD -- www/index.html ;;
  --done) git -C "$root" log -1 --format=%H -- www/index.html > ESP32_BASE; echo "base: $(cat ESP32_BASE)" ;;
  *) git -C "$root" diff "$base"..HEAD -- www/index.html ;;
esac
