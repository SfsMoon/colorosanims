#!/bin/bash
# Resolve an OTA build on roms.danielspringer.at and prepare a session for getpart.sh
# usage: resolve_build.sh <workdir> "<device label>" <region> <version_index>
#   e.g. resolve_build.sh work/web "OP 15" GLO 0
# Device labels / regions / versions: https://roms.danielspringer.at/api/ota.php?device=OP+15
set -e
W="$1"; D="$2"; R="$3"; V="${4:-0}"
B=https://roms.danielspringer.at
mkdir -p "$W"
curl -sS -m 60 -c "$W/cj" -b "$W/cj" "$B/index.php?view=ota" -o "$W/ota.html"
C=$(grep -oE 'name="csrf" value="[0-9a-f]+"' "$W/ota.html" | head -1 | grep -oE '[0-9a-f]{20,}')
K=$(grep -oE 'name="k" value="[0-9a-f]+"' "$W/ota.html" | head -1 | grep -oE '[0-9a-f]{8,}')
curl -sS -m 90 -c "$W/cj" -b "$W/cj" -e "$B/index.php?view=ota" -o /dev/null \
  --data-urlencode "device=$D" --data-urlencode "region=$R" --data-urlencode "version_index=$V" \
  --data-urlencode "csrf=$C" --data-urlencode "k=$K" "$B/index.php?view=ota"
curl -sS -m 60 -c "$W/cj" -b "$W/cj" "$B/index.php?view=ota" -o "$W/res.html"
grep -q 'data-ota-key=' "$W/res.html" && echo "OK: build resolved, now run: tools/getpart.sh $W <partition> <outdir>"
