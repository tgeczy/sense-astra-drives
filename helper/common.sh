# Sourced by the management commands and boot worker under Android's system sh.
base=/data/adb/astradrives
boot=/data/adb/service.d/92-astradrives.sh
ui=com.extra.han.astradrives
fm=com.jawon.han.filemanager
mp=com.jawon.han.media.player
note=com.selvashc.han.hannotepad
word=com.selvas.office.word
umask 077

fail() { echo "$*" >&2; exit 1; }
exists() { [ -e "$1" ] || [ -L "$1" ]; }
ours() {
    [ -d "$base" ] && [ ! -L "$base" ] &&
    [ "$(stat -c %u:%a "$base")" = 0:700 ] &&
    [ "$(cat "$base/format" 2>/dev/null)" = astra-drives-v1 ]
}
owner() {
    # The name is one of the package constants above. Cross-check the user
    # 0 package manager entry against its actual app data directory.
    uid=$(cmd package list packages --user 0 -U "$1" | awk -v p="package:$1" '$1 == p {print $2}')
    case "$uid" in
        uid:1[0-9][0-9][0-9][0-9]) uid=${uid#uid:} ;;
        *) return 1 ;;
    esac
    data=/data/user/0/$1
    [ -d "$data" ] && [ ! -L "$data" ] && [ "$(stat -c %u "$data")" = "$uid" ] || return 1
    echo "$uid"
}
digest() { /system/bin/sha256sum -b "$1"; }
apk_digest() {
    apk=$(cmd package path --user 0 "$ui") || return 1
    apk=${apk#package:}
    case "$apk" in /data/app/*/base.apk) [ -f "$apk" ] || return 1 ;; *) return 1 ;; esac
    digest "$apk"
}
trusted_ui() {
    [ -s "$base/apk.sha" ] && actual=$(apk_digest) && [ "$actual" = "$(cat "$base/apk.sha")" ]
}
valid_worker() {
    case "$1" in ''|*[!0-9]*) return 1 ;; esac
    [ "$(stat -c %u "/proc/$1" 2>/dev/null)" = 0 ] &&
    [ "$(tr '\000' ' ' <"/proc/$1/cmdline")" = "/system/bin/sh $base/drives.sh " ]
}
valid_relay() {
    case "$1" in ''|*[!0-9]*) return 1 ;; esac
    [ "$(readlink "/proc/$1/exe" 2>/dev/null)" = "$base/netmount" ]
}
