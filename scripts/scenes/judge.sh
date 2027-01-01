#!/bin/bash
# SPDX-License-Identifier: GPL-3.0-or-later
# judge.sh NAME SCENE YAW HDR|Night [show options]: ordinary, merged and Auto, in the hand and lying still
# Photos go to $OUT/hdr or $OUT/night. OUT is $SCENES/photos if it is not set.
. "$(dirname "$0")/lib.sh"; n=$1; s=$2; y=$3; k=$4; shift 4; d=${k,,}; mkdir -p "$OUT/$d"
one() { mode $2 2; [ $2 = Auto ] && sleep 4; l=$(label | cut -d: -f2-); t=$SECONDS; f=$(photo "$d/$n-$1-${2,,}"); echo "$n $1 $2:${l%\"} ($((SECONDS-t)) s)"; }
scene show "$s" "$y" shake=1 "$@" || exit 1; $A shell am force-stop $P; start 3
one hand Off; one hand $k; one hand Auto
scene show "$s" "$y" shake=0 "$@" || exit 1; sleep 2; one still Off; one still $k
scene truth "$OUT/$d/$n-truth.png"; ae=$(python3 -I -B -c 'import sys;sys.path.insert(0,sys.argv[1]);import scene;print(scene.ae_at(scene.load_state())*1000/8)' "$S")
scene truth "$OUT/$d/$n-truth3.png" "ae=$ae"
python3 -I "$S/measure.py" "$OUT/$d/$n"
