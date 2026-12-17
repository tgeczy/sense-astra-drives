#!/usr/bin/env python3
"""Manage Astra Drives on an already rooted BrailleSense over ADB."""
from __future__ import annotations

import argparse
import base64
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys

from build import OUT, PAYLOAD, ROOT, require, sha

COMMANDS = {"status": "report", "check": "preflight", "disconnect": "disconnect",
            "disable": "stop_worker", "enable": "start_worker", "remove": "remove_helper"}
FILES = {"out/mount": "mount", "out/netmount": "netmount", "helper/common.sh": "common.sh",
         "helper/drives.sh": "drives.sh", "helper/92-astradrives.sh": "startup"}


def load_build(scratch):
    manifest = OUT / "install.json"
    require(manifest.is_file(), "Run python build.py first.")
    meta = json.loads(manifest.read_text(encoding="utf-8"))
    require(meta["scratch"] is scratch,
            "Build and install must agree. Use --scratch on both commands or on neither.")
    require(set(meta["sha256"]) == set(PAYLOAD), "Build outputs changed. Rebuild first.")
    for path in PAYLOAD:
        file = ROOT / path
        require(file.is_file() and not file.is_symlink() and sha(file) == meta["sha256"][path],
                f"{path} is missing or has changed. Rebuild before installing.")
    return meta["sha256"]


def stage(hashes):
    # Send fixed files to a private directory over stdin. No executable on
    # shared storage, user-supplied filenames or secrets in the command line.
    for path, target in FILES.items():
        data = (ROOT / path).read_bytes()
        require(hashlib.sha256(data).hexdigest() == hashes[path], "File changed during installation.")
        yield "base64 -d >incoming <<'ASTRA_EOF'"
        yield base64.encodebytes(data).decode("ascii").rstrip()
        yield "ASTRA_EOF"
        yield f'[ "$(digest incoming)" = "{hashes[path]}" ] || fail "Transfer failed for {target}."'
        if path.startswith("helper/"):
            yield "/system/bin/sh -n incoming"
        yield "chmod 700 incoming"
        yield f"mv -f incoming {target}"


def script(action, scratch=False, mini=False, hashes=None, bs7=False):
    lines = ["set -eu", f"scratch={int(scratch)}", f"allow_mini={int(mini)}", f"allow_bs7={int(bs7)}"]
    for name in ("common.sh", "control.sh"):
        lines.append((ROOT / "helper" / name).read_text(encoding="utf-8"))
    # Parse the entire payload before starting. Give package tools an empty
    # stdin so they cannot consume the remaining script on an ADB stream.
    lines.extend(["astra_manage() {", "platform"])
    if action in ("before", "after"):
        lines.extend([f'expected={hashes["out/AstraDrives.apk"]}', "preflight", "allow_install"])
        if action == "after":
            lines.append('[ "$(apk_digest)" = "$expected" ] || fail "Unexpected installed APK."')
            lines.append("begin_setup")
            lines.extend(stage(hashes))
            lines.append("configure")
    else:
        if action not in ("check", "status"):
            lines.append('ours || fail "Public helper is not installed."')
        lines.append(COMMANDS[action])
        if action in ("disconnect", "disable", "enable"):
            lines.append("report")
    lines.extend(["}", "astra_manage </dev/null"])
    return ("\n".join(lines) + "\n").encode("utf-8")


def find_adb():
    home = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    if home:
        exe = Path(home) / "platform-tools" / ("adb.exe" if os.name == "nt" else "adb")
        if exe.is_file():
            return str(exe)
    found = shutil.which("adb")
    require(found, "Install Android platform-tools and set ANDROID_HOME or put adb on PATH.")
    return found


def choose_device(adb, serial):
    # Bind all steps to the same transport. Reconnecting USB requires a new
    # invocation, even if another unit is the only one attached at that point.
    cmd = [adb, "-s", serial] if serial else [adb]
    selected = subprocess.check_output([*cmd, "get-serialno"], text=True, timeout=20).strip()
    require(selected and selected != "unknown", "Authorize ADB on one device and retry.")
    listing = subprocess.check_output([adb, "devices", "-l"], text=True, timeout=20)
    matches = [fields for line in listing.splitlines() if len(fields := line.split()) > 1
               and fields[0] == selected and fields[1] == "device"]
    require(len(matches) == 1, "Need exactly one matching, authorized device.")
    ids = [v.partition(":")[2] for v in matches[0] if v.startswith("transport_id:")]
    require(len(ids) == 1 and ids[0].isdigit(), "Update adb platform-tools for transport ID support.")
    return [adb, "-t", ids[0]]


def run(cmd, data=None):
    result = subprocess.run(cmd, input=data, timeout=120)
    require(result.returncode == 0, "Device command failed. Read the message above before retrying.")


def manage(action, serial=None, scratch=False, mini=False, bs7=False):
    hashes = load_build(scratch) if action == "install" else None
    cmd = choose_device(find_adb(), serial)

    def send(step):
        run([*cmd, "shell", "-T", "su", "-mm", "-c", "sh"], script(step, scratch, mini, hashes, bs7))

    if action == "install":
        send("before")
        run([*cmd, "install", "--user", "0", "-r", str(OUT / "AstraDrives.apk")])
        send("after")
    else:
        send(action)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=["check", "install", "status", "disconnect", "disable", "enable", "remove"])
    parser.add_argument("--serial", help="Choose an authorized ADB device when more than one is attached")
    parser.add_argument("--scratch", action="store_true", help="Check or install the optional Selvas scratch area")
    models = parser.add_mutually_exclusive_group()
    models.add_argument("--allow-mini", action="store_true", help="Allow installation on an untested H620B")
    models.add_argument("--allow-bs7", action="store_true", help="Install experimental network support on H732B or H740B")
    args = parser.parse_args()
    if args.scratch and args.action not in ("check", "install"):
        parser.error("--scratch only applies to check and install.")
    if (args.allow_mini or args.allow_bs7) and args.action != "install":
        parser.error("Model opt-ins only apply to install.")
    if args.allow_bs7 and args.scratch:
        parser.error("BS7 supports network places only. Omit --scratch.")
    manage(args.action, args.serial, args.scratch, args.allow_mini, args.allow_bs7)


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, KeyError, subprocess.SubprocessError) as error:
        sys.exit(f"Device command failed. {error}")
