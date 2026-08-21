#!/bin/sh
# apk-delta.sh - make and apply binary patches between two builds of the same APK.
#
# The app APK is ~36.8 MB, and 29 MB of that is the bootstrap tarball, which is byte-identical
# between builds that did not change it. A patch for a code-only change is therefore ~330 KB
# rather than 36.8 MB - measured, not estimated.
#
#   ./apk-delta.sh make  old.apk new.apk out.xdelta
#   ./apk-delta.sh apply old.apk out.xdelta rebuilt.apk
#
# On the phone: pkg install xdelta3 (360 KB installed). Keep the APK you installed from - it is
# the "old.apk" every future patch is computed against, and the patch is worthless without it.
#
# The patch is exact: applying it reproduces the new APK byte for byte, signature included.
# Verify with the sha256 published alongside it before installing.
set -e

usage() { echo "usage: $0 make  <old.apk> <new.apk> <patch>"; \
          echo "       $0 apply <old.apk> <patch> <out.apk>"; exit 2; }

command -v xdelta3 >/dev/null || { echo "xdelta3 not found: pkg install xdelta3" >&2; exit 1; }

case "$1" in
  make)
    [ $# -eq 4 ] || usage
    # -9 for the smallest patch, -S djw for secondary compression of the instruction stream.
    xdelta3 -e -9 -S djw -f -s "$2" "$3" "$4"
    echo "patch:  $4  ($(wc -c < "$4") bytes)"
    echo "target: $(sha256sum "$3" | cut -d' ' -f1)"
    ;;
  apply)
    [ $# -eq 4 ] || usage
    xdelta3 -d -f -s "$2" "$3" "$4"
    echo "rebuilt: $4"
    echo "sha256:  $(sha256sum "$4" | cut -d' ' -f1)"
    echo "Compare that against the published sha256 before installing."
    ;;
  *) usage ;;
esac
