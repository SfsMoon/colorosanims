#!/bin/bash
# usage: getpart.sh <webdir with cj/res.html> <partition> <outdir>
set -e
W="$1"; P="$2"; O="$3"
B=https://roms.danielspringer.at
K=$(grep -oE 'data-ota-key="[0-9a-f]+"' "$W/res.html" | grep -oE '[0-9a-f]{8,}')
C=$(grep -oE 'data-csrf="[0-9a-f]+"' "$W/res.html" | grep -oE '[0-9a-f]{20,}')
J=$(curl -sS -m 120 -c "$W/cj" -b "$W/cj" -e "$B/index.php?view=ota" --form-string "k=$K" --form-string "csrf=$C" --form-string "p=$P" "$B/ota_extract.php?op=start")
echo "start: $J"
T=$(echo "$J" | python3 -I -c "import json,sys;print(json.load(sys.stdin).get('token',''))")
ST=$(echo "$J" | python3 -I -c "import json,sys;print(json.load(sys.stdin).get('state',''))")
while [ "$ST" != "ready" ]; do
  sleep 10
  J=$(curl -sS -m 60 -c "$W/cj" -b "$W/cj" "$B/ota_extract.php?op=status&token=$T")
  ST=$(echo "$J" | python3 -I -c "import json,sys;print(json.load(sys.stdin).get('state',''))")
  echo "status: $J" | cut -c1-200
  case "$ST" in ready|queued|running) ;; *) echo FAIL; exit 1;; esac
done
curl -sS -L -m 3600 -c "$W/cj" -b "$W/cj" -o "$O/$P.img.part" "$B/ota_extract.php?op=download&token=$T"
mv "$O/$P.img.part" "$O/$P.img"; ls -la "$O/$P.img"; file "$O/$P.img" 2>/dev/null || head -c 2048 "$O/$P.img" | xxd | sed -n '64,66p'
