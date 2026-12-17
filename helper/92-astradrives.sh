#!/system/bin/sh
base=/data/adb/astradrives
[ ! -L "$base" ] && [ -d "$base" ] && [ "$(stat -c %u:%a "$base")" = 0:700 ] || exit 1
[ ! -e "$base/disabled" ] && [ -x "$base/drives.sh" ] || exit 0
umask 077
/system/bin/nohup /system/bin/sh "$base/drives.sh" </dev/null >>"$base/last.log" 2>&1 &
exit 0
