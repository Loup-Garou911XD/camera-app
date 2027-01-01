#!/bin/bash
# SPDX-License-Identifier: GPL-3.0-or-later
# walk.sh DIR SCENE YAW MODE PHASE... : presses the shutter so many seconds after the walker has started at the left.
# The emulated camera begins to expose about 2 s later.
# In the hand and lying still. Photos go to $OUT/DIR. The shutter is at 540 2128, its place on a 1080x2400 screen.
. "$(dirname "$0")/lib.sh"; d=$1; s=$2; y=$3; m=$4; shift 4; mkdir -p "$OUT/$d"
for h in 1 0; do scene show "$s" "$y" walk=1 shake=$h || exit 1; $A shell am force-stop $P; start 3; mode $m 3; echo "$(label)"
for p in "$@"; do old=$(newest); c=$(python3 -c "print(int($p*100))"); $A shell "read u x < /proc/uptime; h=\${u#*.}; h=\${h#0}; w=\$(( (500 + $c - (\${u%.*} % 5) * 100 - h) % 500 )); usleep \$((w*10000)); input tap 540 2128"
 for k in $(seq 60); do f=$(newest); [ "$f" != "$old" ] && [[ "$f" != .pending* ]] && break; sleep 0.4; done; sleep 0.4
 n=walk-$([ $h = 1 ] && echo hand || echo still)-${m,,}-$p; [ "$f" = "$old" ] && { echo "no photo for $n"; continue; }
 $A pull "/sdcard/DCIM/Camera/$f" "$OUT/$d/$n.jpg" > /dev/null 2>&1; echo $n; done; done
