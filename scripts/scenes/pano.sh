#!/bin/bash
# SPDX-License-Identifier: GPL-3.0-or-later
# pano.sh NAME SCENE FROM TO STEP [show options]: ordinary photos while the phone turns. Their true angles go to angles.csv
# Photos go to $OUT/pano/NAME. Check them with: python3 -I angles.py $OUT/pano/NAME SCENE
. "$(dirname "$0")/lib.sh"; n=$1; s=$2; from=$3; to=$4; step=$5; shift 5; D=$OUT/pano/$n; mkdir -p "$D"
scene show "$s" "$from" "$@" || exit 1; $A shell am force-stop $P; start 3; mode Off 1
echo "file,yaw,pitch,roll" > "$D/angles.csv"; RANDOM=7; i=0
for y in $(seq $from $step $to); do
  j() { python3 -c "print(round($1+($RANDOM/32767-.5)*$2,2))"; }
  a=$(j $y 2.4); b=$(j 0 1.6); c=$(j 0 1.4); old=$(newest); scene turn $a $b $c || exit 1; sleep 1.3
  $A shell input tap 540 2128; for k in $(seq 40); do f=$(newest); [ "$f" != "$old" ] && [[ "$f" != .pending* ]] && break; sleep 0.4; done; sleep 0.3
  [ "$f" = "$old" ] && { echo "no photo at $y"; continue; }
  o=$(printf %02d $i); $A pull "/sdcard/DCIM/Camera/$f" "$D/$o.jpg" >/dev/null 2>&1; echo "$o.jpg,$a,$b,$c" >> "$D/angles.csv"; i=$((i+1))
done; cat "$D/angles.csv" | wc -l
