# SPDX-License-Identifier: GPL-3.0-or-later
# Helpers for the emulator. Source it from bash.
S=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
export SCENES=${SCENES:-$HOME/android-build/real-scenes} OPENCV_IO_ENABLE_OPENEXR=1
OUT=${OUT:-$SCENES/photos}; P=io.github.loupgarou911xd.camera.debug; A="adb -s emulator-5554"
export ANDROID_SERIAL=emulator-5554 # for scene.py
[ -n "$ANDROID_HOME" ] && PATH=$PATH:$ANDROID_HOME/platform-tools
# One user of the emulator at a time. A caller that holds the lock already sets EMULATOR_LOCKED.
[ -n "$EMULATOR_LOCKED" ] || { exec 9> "$(dirname "$SCENES")/emulator.lock"; flock -w 100 9 || { echo locked; exit 9; }; }
start() { $A shell am force-stop $P; $A shell pm grant $P android.permission.CAMERA; $A shell am start -W -n $P/io.github.loupgarou911xd.camera.MainActivity >/dev/null; sleep ${1:-3}; }
ui() { $A shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; $A shell cat /sdcard/ui.xml; }
tap() { b=$(ui | grep -oE "(text|content-desc)=\"$1\"[^>]*bounds=\"[^\"]+\"" | tail -1 | grep -oE 'bounds="[^"]+"' | grep -oE '[0-9]+' | tr '\n' ' '); set -- $b "$1"; [ -n "$5" ] && $A shell input tap $((($1+$3)/2)) $((($2+$4)/2)) || echo "not found: $1"; }
newest() { $A shell "ls -t /sdcard/DCIM/Camera | head -${1:-1}" | tr -d '\r'; }
photo() { # photo NAME: presses the shutter, waits for a finished file and pulls it into $OUT
  local old=$(newest) n i; tap "${2:-Take photo}"; for i in $(seq 60); do n=$(newest); [ "$n" != "$old" ] && [[ "$n" != .pending* ]] && break; sleep 0.5; done
  [ "$n" = "$old" ] && { echo "no new file for $1"; return 1; }; sleep 0.5
  $A pull "/sdcard/DCIM/Camera/$n" "$OUT/$1.${n##*.}" >/dev/null 2>&1; echo "$OUT/$1.${n##*.}"; }
mode() { tap "Night and HDR[^\"]*"; sleep 1; tap "$1"; sleep ${2:-2}; } # mode Off|Auto|Night|HDR
label() { ui | grep -oE 'content-desc="Night and HDR[^"]*"'; }
scene() { python3 -I "$S/scene.py" "$@"; }
