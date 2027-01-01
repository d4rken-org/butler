#!/bin/bash
# Builds one design sheet per occasion plus an overview from capture.sh output.
# usage: sheets.sh <capture-dir> <out-dir>
set -euo pipefail
in=$1 out=$2
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
mkdir -p "$out"
cell() { # occasion name label; prints the path of the labelled cell
  local src="$in/$1-$2.png" dir
  [[ -f $src ]] || { echo "missing capture: $src" >&2; return 1; }
  dir=$(mktemp -d "$tmp/cell.XXXXXX") || return 1
  if [[ $3 == antenna:* ]]; then
    # The left antenna's corner of the 512 canvas (x 100-260, y 20-150) at 2x
    convert "$src" -gravity center -crop 880x880+0+0 +repage -gravity northwest -crop 262x213+184+53 +repage \
      -resize 200% "$dir/c.png" || return 1
    set -- "$1" "$2" "${3#antenna:}"
  elif [[ $2 == small-* ]]; then
    # 44dp at the device's density, shown at native size inside a cell plus 3x nearest-neighbour
    convert "$src" -gravity center -crop 140x140+0+0 +repage \( +clone -filter point -resize 300% \) \
      -background '#f5faf2' -gravity center +append -resize 440x440 -extent 440x440 "$dir/c.png" || return 1
  else
    # 960 keeps a greeting lift that reaches above the 840 px mascot box in the picture
    convert "$src" -gravity center -crop 960x960+0+0 +repage -resize 440x440 "$dir/c.png" || return 1
  fi
  convert "$dir/c.png" -background white -gravity north -splice 0x34 -pointsize 22 -annotate +0+6 "$3" \
    "$dir/cell.png" || return 1
  echo "$dir/cell.png"
}
row() { # occasion spec... ; writes the row to stdout
  local o=$1 f files=()
  shift
  for spec in "$@"; do
    f=$(cell "$o" "${spec%%:*}" "${spec#*:}") || return 1
    files+=("$f")
  done
  convert "${files[@]}" -bordercolor white -border 3 +append png:-
}
occasions=(XMAS NEW_YEAR HALLOWEEN ST_PATRICKS APRIL_FOOLS OKTOBERFEST)
for o in "${occasions[@]}"; do
  row "$o" "static:Static Normal" "drink:Drink mid-sip" "standalone:Standalone drink" "greeting:Greeting peak" "wink:Wink" > "$tmp/r1.png"
  row "$o" "hatoff-rest:Hat-off rest" "hatoff-peak:Hat-off lift peak" "hatoff-doffed:Hat-off doffed" "dark-static:Dark static" "dark-standalone:Dark drink" > "$tmp/r2.png"
  row "$o" "small-static:44dp static (1x + 3x)" "small-standalone:44dp drink (1x + 3x)" > "$tmp/r3.png"
  row "$o" "static:antenna:Static" "drink:antenna:Drink" "standalone:antenna:Standalone" \
    "wink-rest:antenna:Wink rest" "wink:antenna:Wink peak" "greeting-rest:antenna:Greeting rest" \
    "hatoff-rest:antenna:Hat-off rest" > "$tmp/r4.png"
  convert "$tmp/r1.png" "$tmp/r2.png" "$tmp/r3.png" -background white -gravity west -append "$tmp/top.png"
  convert "$tmp/top.png" \( "$tmp/r4.png" -gravity north -background white -splice 0x40 -pointsize 26 \
    -annotate +0+6 "Left antenna close-up (2x)" \) -background white -gravity west -append \
    -gravity north -splice 0x50 -pointsize 34 -annotate +0+8 "$o" "$out/$o.png"
done
overview=()
for o in NONE "${occasions[@]}"; do
  row "$o" "static:$o static" "standalone:drink" "greeting:greeting peak" "hatoff-doffed:hat-off doffed" "dark-static:dark" "small-static:44dp" > "$tmp/ov-$o.png"
  overview+=("$tmp/ov-$o.png")
done
convert "${overview[@]}" -append -resize 60% "$out/overview.png"
