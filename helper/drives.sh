#!/system/bin/sh
set -u
cd /data/adb/astradrives || exit 1
. ./common.sh
select_profile "$(getprop ro.product.model)" "$(getprop ro.build.version.sdk)"
ours && [ "$model" = "$(cat model)" ] || exit 1
[ "$family" = 6 ] || [ ! -e scratch ] || exit 1
dest=/storage/emulated/0/AstraDisk
attach() {
    [ "$family" = 6 ] && [ ! -e disabled ] && [ -f scratch ] || return 1
    p=$(pidof "$1") || return 1
    grep -q ' /mnt/selvas ext4 ' /proc/mounts || return 1
    ./mount "$p" attach
}
network_view() {
    [ -n "$1" ] && [ -s net.pid ] && [ ! -e disabled ] && [ -x ./netmount ] || return 0
    n=$(pidof "$1") || return 0
    ./netmount "$n" view
}
open_drive() {
    case "$2" in
        OpenAstra) [ "$family" = 6 ] && [ -f scratch ] || return; path=$dest ;;
        OpenFlash) [ "$family" = 6 ] || return; path=/storage/emulated/0 ;;
        OpenSD) [ "$family" = 6 ] || return; path=/storage/0; [ -d "$path" ] || return ;;
        OpenNetwork|OpenMounted) path=/storage/emulated/0/AstraNetwork ;;
        *) return ;;
    esac
    [ "$(stat -c %u /proc/$1 2>/dev/null)" = "$ui_uid" ] || return
    [ "$(tr -d '\000' </proc/$1/cmdline)" = "$ui" ] || return
    dumpsys activity activities | foreground "$2" || return
    trusted_ui || return
    if ! pidof "$fm" >/dev/null; then
        am start -W -n "$entry" </dev/null 2>&1 | grep -Ei "error|failed|exception" || :
    fi
    if [ "$path" = "$dest" ]; then attach "$fm" || return; fi
    if [ "$path" = /storage/emulated/0/AstraNetwork ]; then
        fpid=$(pidof "$fm") || return
        if [ "$2" = OpenNetwork ]; then
            [ -x ./netmount ] || return
            : >net.log
            ./netmount "$fpid" attach </dev/null >>net.log 2>&1 9>&- &
            relay=$!
            i=0
            while ! grep -qx READY net.log; do
                kill -0 "$relay" 2>/dev/null || return
                i=$((i+1))
                if [ "$i" -gt 80 ]; then kill -TERM "$relay" 2>/dev/null; return; fi
                sleep 0.1
            done
            echo "$relay" >net.pid
            if ! ./netmount "$fpid" view; then
                kill -TERM "$relay" 2>/dev/null
                return
            fi
            network_view "$mp"
            network_view "$note"
            network_view "$note_extra"
            network_view "$word"
        else
            network_view "$fm"
        fi
        ./netmount "$fpid" status || return
    fi
    focus_folder "$path" 2>&1 | grep -Ei "error|failed|exception" || :
}
{
flock -n 9 || exit 0
[ ! -e disabled ] || exit 0
echo $$ >pid
watch=
cleanup() {
    [ -z "$watch" ] || kill "$watch" 2>/dev/null
    if [ -s net.pid ]; then
        net=$(cat net.pid)
        if valid_relay "$net"; then kill -TERM "$net" 2>/dev/null; fi
    fi
    rm -f events pid ready
}
trap cleanup EXIT
trap 'exit 0' TERM HUP INT
rm -f events ready
mkfifo events || exit 1
while [ "$(getprop sys.boot_completed)" != 1 ] || [ ! -d /storage/emulated/0 ] || [ ! -d "/data/user/0/$fm" ]; do
    [ ! -e disabled ] || exit 0
    sleep 3
done
read -r ui_uid fm_uid mp_uid note_uid word_uid <owners || exit 1
trusted_ui && [ "$(owner "$ui")" = "$ui_uid" ] && [ "$(owner "$fm")" = "$fm_uid" ] &&
    [ "$(owner "$mp")" = "$mp_uid" ] || fail "Package changed. Run device.py install again."
logcat -b events -v brief -T 1 -s am_proc_start wm_on_resume_called >events 9>&- &
watch=$!
attach "$fm"
attach "$mp"
: >ready
while read -r line; do
    [ ! -e disabled ] || break
    case "$line" in
      *am_proc_start*",$fm_uid,$fm,"*|*wm_on_resume_called*",$fm."*) attach "$fm"; network_view "$fm" ;;
      *am_proc_start*",$mp_uid,$mp,"*|*wm_on_resume_called*",$mp."*) attach "$mp"; network_view "$mp" ;;
      *am_proc_start*",$note_uid,$note,"*|*am_proc_start*",$note_uid,$note_extra,"*|*wm_on_resume_called*",$note."*)
        network_view "$note"; network_view "$note_extra" ;;
      *am_proc_start*",$word_uid,$word,"*|*wm_on_resume_called*",$word."*) network_view "$word" ;;
      *wm_on_resume_called*",$ui.Open"*)
        proc=${line#*\(}; proc=${proc%%\)*}; proc=${proc##* }
        case "$proc" in ''|*[!0-9]*) continue ;; esac
        activity=${line#*,$ui.}
        open_drive "$proc" "${activity%%,*}" ;;
    esac
done <events
} 9>lock
