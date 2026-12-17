# Sent by device.py over USB. Network names and passwords are never arguments.
# common.sh and the selected model/scratch flags precede this file.
platform() {
    [ "$(id -u)" = 0 ] || fail "Magisk root for the ADB shell is required."
    [ "$(readlink /proc/1/ns/mnt)" = "$(readlink /proc/$$/ns/mnt)" ] || fail "Need Magisk's main mount namespace."
    select_profile "$(getprop ro.product.model)" "$(getprop ro.build.version.sdk)"
    [ "$(getprop ro.product.cpu.abi)" = arm64-v8a ] || fail "This build requires arm64."
    if [ "$model" = H620B ]; then echo "BrailleSense 6 Mini is untested."; fi
    if [ "$family" = 7 ]; then
        echo "Experimental BrailleSense 7 network support. No hardware validation yet."
    fi
    [ "$(getprop sys.boot_completed)" = 1 ] && [ "$(am get-current-user)" = 0 ] &&
        [ -d /storage/emulated/0 ] || fail "Start Android, unlock user 0 and retry."
    version=$(magisk -v) || fail "Magisk is required."
    echo "$model, Android $(getprop ro.build.version.release), arm64, user 0, Magisk $version"
}
require_activity() {
    target=$(cmd package resolve-activity --brief --user 0 -n "$1" | tail -n 1)
    [ "$target" = "$1" ] || [ "$target" = "$fm/$fm.${1#*/.}" ] ||
        fail "Missing File Manager component $1"
}
check_features() {
    if [ "$family" = 7 ] && [ "$scratch" = 1 ]; then
        fail "Scratch is unavailable on BS7. Build and install without --scratch."
    fi
}
directory_ok() {
    [ -d "$1" ] && [ ! -L "$1" ] || return 1
    case "$(stat -c %u:%a "$1")" in 0:7[015][015]) return 0 ;; *) return 1 ;; esac
}
empty_target() {
    exists "$1" || return 0
    [ -d "$1" ] && [ ! -L "$1" ] && items=$(ls -A "$1") && [ -z "$items" ] ||
        fail "Flashdisk/$2 must be absent or empty. Move your files yourself first."
}
check_boot() {
    exists "$boot" || return 0
    ours && [ -f "$boot" ] && [ ! -L "$boot" ] && [ -s "$base/boot.sha" ] &&
        [ "$(digest "$boot")" = "$(cat "$base/boot.sha")" ] ||
        fail "Unexpected service.d entry. Leaving it untouched."
}
active() {
    [ -s "$base/net.pid" ] && valid_relay "$(cat "$base/net.pid")" && return 0
    grep -q ' /data/adb/astradrives/.network ' /proc/self/mountinfo
}
preflight() {
    check_features
    command -v magisk >/dev/null && [ -c /dev/fuse ] && directory_ok /data/adb &&
        directory_ok /data/adb/service.d || fail "Check Magisk, service.d permissions and /dev/fuse."
    for tool in awk base64 flock mkfifo logcat nohup sha256sum stat cmd am dumpsys pidof tail; do
        [ -x "/system/bin/$tool" ] || fail "Missing Android tool $tool"
    done
    check_clients
    if [ "$scratch" = 1 ]; then
        echo "Scratch files on the Selvas partition may survive factory reset."
        [ -b /dev/block/by-name/selvas ] && [ ! -L /mnt/selvas ] &&
            grep -q ' /mnt/selvas rw,.* - ext4 /dev/block/by-name/selvas ' /proc/self/mountinfo ||
            fail "No matching writable Selvas volume."
        dir=/mnt/selvas/AstraDisk
        if exists "$dir"; then
            [ -d "$dir" ] && [ ! -L "$dir" ] && [ "$(stat -c %u:%g:%a "$dir")" = "$file_uid:$player_uid:710" ] ||
                fail "Unexpected scratch directory. No files changed."
            echo "Existing scratch folder will be reused."
        fi
    fi
    if exists /data/adb/astradisk || exists /data/adb/service.d/92-astradisk.sh; then
        fail "An earlier private Astra Disk helper is present. Do not run both versions."
    fi
    if exists "$base"; then
        ours || fail "Unexpected helper directory. Refusing to replace it."
        if active; then fail "Disconnect the network place before updating."; fi
    fi
    check_boot
    empty_target /storage/emulated/0/AstraNetwork AstraNetwork
    if [ "$scratch" = 1 ]; then empty_target /storage/emulated/0/AstraDisk AstraDisk; fi
    echo "Device checks passed."
}
check_clients() {
    file_uid=$(owner "$fm") && player_uid=$(owner "$mp") && [ "$file_uid" != "$player_uid" ] ||
        fail "Expected BS$family File Manager and Media Player were not found."
    require_activity "$entry"
    if [ "$family" = 7 ]; then
        require_activity "$fm/.picker.PickerActivity"
    else
        require_activity "$fm/.FileListActivity"
    fi
    echo "Found BS$family File Manager and Media Player."
    for package in "$note" "$word"; do
        if owner "$package" >/dev/null; then echo "Optional reader found $package"; fi
    done
}
allow_install() {
    check_features
    if [ "$family" = 7 ] && [ "$allow_bs7" != 1 ]; then
        fail "BS7 network support is experimental. Review the README before using --allow-bs7."
    fi
    if [ "$family" != 7 ] && [ "$allow_bs7" = 1 ]; then
        fail "The selected device is not a BS7. Check your ADB selection."
    fi
    if [ "$model" = H620B ] && [ "$allow_mini" != 1 ]; then
        fail "This Mini is untested. Review the README before using --allow-mini."
    fi
    if cmd package path --user 0 "$ui" | grep -q '^package:'; then
        if ! (ours && trusted_ui) && [ "$(apk_digest)" != "$expected" ]; then
            fail "An unmanaged or modified Astra Drives APK is present. No changes made."
        fi
    fi
}
wait_gone() {
    count=0
    while "$1" "$2"; do
        count=$((count+1))
        [ "$count" -lt 100 ] || fail "Helper is still busy. Leave files alone and reboot."
        sleep 0.1
    done
}
disconnect() {
    if [ -s "$base/net.pid" ]; then
        relay=$(cat "$base/net.pid")
        if valid_relay "$relay"; then
            kill -TERM "$relay" || fail "Cannot stop the network mount."
            wait_gone valid_relay "$relay"
        fi
    fi
    if active; then fail "Network mount still present. Reboot before updating."; fi
}
stop_worker() {
    : >"$base/disabled"
    if [ -s "$base/pid" ]; then
        worker=$(cat "$base/pid")
        if valid_worker "$worker"; then
            kill -TERM "$worker" || fail "Cannot stop the worker."
            wait_gone valid_worker "$worker"
        fi
    fi
    disconnect
    if [ -f "$base/scratch" ] && [ -x "$base/mount" ]; then
        for client in "$fm" "$mp"; do
            if p=$(pidof "$client"); then
                if grep -q ' /storage/emulated/0/AstraDisk ' "/proc/$p/mountinfo"; then
                    "$base/mount" "$p" detach || fail "Could not detach scratch. Reboot before continuing."
                fi
            fi
        done
    fi
    rm -f "$base/ready"
}
begin_setup() {
    if ours; then
        stop_worker
    else
        mkdir -m 700 "$base" || fail "Cannot reserve helper directory."
        echo astra-drives-v1 >"$base/format"
        : >"$base/disabled"
    fi
    check_boot
    cd "$base" || fail "Cannot access helper directory."
}
start_worker() {
    check_boot
    [ -x "$boot" ] && trusted_ui || fail "Install the matching build before enabling."
    if [ -s "$base/pid" ] && valid_worker "$(cat "$base/pid")"; then
        echo "Worker already running."
        return 0
    fi
    rm -f "$base/disabled" "$base/ready"
    /system/bin/sh "$boot"
    count=0
    while [ ! -f "$base/ready" ]; do
        count=$((count+1))
        [ "$count" -lt 100 ] || fail "Worker did not become ready. Check last.log and run device.py status."
        sleep 0.1
    done
    valid_worker "$(cat "$base/pid")" || fail "Worker failed to start."
    echo "Astra Drives is running. Open Programs in the main menu."
}
configure() {
    check_features
    [ "$(apk_digest)" = "$expected" ] || fail "Installed APK does not match this build."
    app_uid=$(owner "$ui") || fail "Could not identify the installed APK."
    file_uid=$(owner "$fm") && player_uid=$(owner "$mp") || fail "Client package changed."
    note_uid=$(owner "$note" || echo 0)
    word_uid=$(owner "$word" || echo 0)
    echo "$app_uid $file_uid $player_uid $note_uid $word_uid" >owners
    chmod 600 owners
    echo "$model" >model
    echo "$expected" >apk.sha
    ./netmount verify owners || fail "Unexpected app owners."
    if [ "$family" = 6 ] && [ "$scratch" = 1 ]; then
        ./mount prepare || fail "Refused scratch folder. Build again without --scratch."
        : >scratch
    else
        rm -f scratch
    fi
    check_boot
    digest startup >boot.next
    mv -f startup "$boot"
    mv -f boot.next boot.sha
    start_worker
}
view_status() {
    client_pid=$(pidof "$1" 2>/dev/null) || { echo "$2 is not running."; return 0; }
    case "$client_pid" in ''|*[!0-9]*) echo "$2 process unavailable."; return 0 ;; esac
    if [ ! -r "/proc/$client_pid/mountinfo" ]; then echo "$2 mount status unavailable."; return 0; fi
    if awk '$5 == "/storage/emulated/0/AstraNetwork" && / - fuse AstraNetwork / {seen=1}
            END {exit !seen}' "/proc/$client_pid/mountinfo"; then
        echo "$2 has the AstraNetwork mount."
    else
        echo "$2 has no AstraNetwork mount."
    fi
}
report() {
    if ! ours; then echo "Public helper is not installed."; return 0; fi
    if [ -e "$base/disabled" ]; then echo "Helper disabled."
    elif [ -f "$base/ready" ] && [ -s "$base/pid" ] && valid_worker "$(cat "$base/pid")"; then echo "Worker ready."
    else echo "Worker stopped or still starting."; fi
    if active; then
        echo "Network place connected."
        view_status "$fm" "File Manager"
        view_status "$mp" "Media Player"
        view_status "$note" "Notepad"
        if [ -n "$note_extra" ]; then view_status "$note_extra" "Second Notepad window"; fi
        view_status "$word" "Word Processor"
    else
        echo "No active network mount."
    fi
    if [ -f "$base/scratch" ]; then echo "Scratch enabled."; else echo "Scratch off."; fi
    if ! trusted_ui; then echo "APK missing or changed."; fi
}
remove_helper() {
    check_boot
    stop_worker
    cd "$base" || fail "Cannot enter helper directory."
    [ ! -e "$boot" ] || rm "$boot"
    rm -f owners apk.sha boot.sha boot.next model mount netmount common.sh drives.sh startup \
        net.pid net.log last.log pid events lock net.lock view.lock scratch ready incoming
    if [ -d .network ]; then rmdir .network || fail "Check the staging directory before cleanup."; fi
    rm -f disabled format
    cd /
    rmdir "$base" || fail "Unrecognized files were left in the helper directory."
    echo "Removed the helper. Kept the APK, saved places, scratch files and Flashdisk folders."
}
