# Sourced by the management commands and boot worker under Android's system sh.
base=/data/adb/astradrives
boot=/data/adb/service.d/92-astradrives.sh
ui=com.extra.han.astradrives
umask 077

fail() { echo "$*" >&2; exit 1; }
select_profile() {
    model=$1
    note_extra=
    case "$model/$2" in
        H632B/31|H620B/31)
            family=6
            fm=com.jawon.han.filemanager
            mp=com.jawon.han.media.player
            note=com.selvashc.han.hannotepad
            word=com.selvas.office.word
            entry=$fm/.DiskListActivity
            ;;
        H732B/35|H740B/35)
            family=7
            fm=com.selvashc.filemanager
            mp=com.selvashc.media.player
            note=com.selvashc.notepad
            note_extra=com.selvashc.notepad.newprocess
            word=com.selvashc.office.word
            entry=$fm/.RootActivity
            ;;
        *) fail "Expected H632B or H620B on API 31, or H732B or H740B on API 35." ;;
    esac
}
foreground() {
    # Different Android releases label the current activity differently.
    # Match a complete component, never a substring or LastResumedActivity.
    awk -v pkg="$ui" -v dest="$1" '
        $1 == "mResumedActivity:" || $1 ~ /^topResumedActivity=ActivityRecord[{]/ || $1 == "ResumedActivity:" {
            matches = 0
            for (i=2; i<=NF; i++) {
                if ($i == pkg "/." dest || $i == pkg "/" pkg "." dest) matches=1
            }
            if ($1 ~ /^topResumedActivity=/) { top=1; topMatches=matches }
            else if (matches) matched=1
        }
        END {exit !(top ? topMatches : matched)}
    '
}
focus_folder() {
    # Paths are chosen by the helper, never taken from logcat or a share.
    case "$family$1" in
        7/storage/emulated/0/AstraNetwork)
            am start -W --activity-single-top --activity-clear-top -n "$entry" --es search_file "$1" </dev/null ;;
        6/storage/emulated/0|6/storage/0|6/storage/emulated/0/AstraDisk|6/storage/emulated/0/AstraNetwork)
            am start -W --activity-clear-top -n "$fm/.FileListActivity" --es parent_path "$1" </dev/null ;;
        *) return 1 ;;
    esac
}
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
