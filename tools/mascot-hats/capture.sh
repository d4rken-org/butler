#!/bin/bash
# Captures the mascot poses of the design sheets on the device in $ANDROID_SERIAL (debug build installed).
# usage: capture.sh <out-dir> [OCCASION...]    (default: NONE and every occasion)
# CELLS=dark-static,dark-standalone limits the run to those cells.
set -euo pipefail
: "${ANDROID_SERIAL:?set ANDROID_SERIAL to the device to capture on}"
export ANDROID_SERIAL
out=$1; shift
all=(NONE XMAS NEW_YEAR HALLOWEEN ST_PATRICKS APRIL_FOOLS OKTOBERFEST)
if (( $# )); then occasions=("$@"); else occasions=("${all[@]}"); fi
for occasion in "${occasions[@]}"; do
  [[ " ${all[*]} " == *" $occasion "* ]] || { echo "unknown occasion: $occasion" >&2; exit 1; }
done
# The static drawables follow the system's night mode, not the app theme alone, so the dark cells switch
# it. Restore whatever the device had, on any exit.
night=$(adb shell cmd uimode night | tr -d '\r')
night=${night#Night mode: }
case $night in
  yes | no | auto) ;;
  *) echo "can't restore night mode '$night', not touching the device" >&2; exit 1 ;;
esac
trap 'adb shell cmd uimode night "$night" >/dev/null || echo "failed to restore night mode $night" >&2' EXIT
mkdir -p "$out"
# name clip frame size dark
cells=(
  "static static 0 320 false" "drink drink 230 320 false" "standalone standalone 230 320 false"
  "hatoff-rest hatoff 100 320 false" "hatoff-peak hatoff 140 320 false" "hatoff-doffed hatoff 180 320 false"
  "greeting greeting 190 320 false" "wink wink 54 320 false"
  "greeting-rest greeting 120 320 false" "wink-rest wink 20 320 false"
  "dark-static static 0 320 true" "dark-standalone standalone 230 320 true"
  "small-static static 0 44 false" "small-standalone standalone 230 44 false"
)
for occasion in "${occasions[@]}"; do
  for cell in "${cells[@]}"; do
    read -r name clip frame size dark <<< "$cell"
    [[ -n "${CELLS:-}" && ",$CELLS," != *",$name,"* ]] && continue
    adb shell cmd uimode night "$([ "$dark" = true ] && echo yes || echo no)" >/dev/null
    adb shell am force-stop eu.darken.butler
    adb shell am start -W -n eu.darken.butler/eu.darken.butler.common.compose.MascotCaptureActivity \
      --es clip "$clip" --ef frame "$frame" --ei size "$size" --ez dark "$dark" --es occasion "$occasion" >/dev/null
    sleep 2
    adb exec-out screencap -p > "$out/$occasion-$name.png"
  done
done
