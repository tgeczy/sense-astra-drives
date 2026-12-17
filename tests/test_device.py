"""Installer tests. Only simulated ADB transports and disposable local files."""
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest
from unittest import mock

import device


class DeviceTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.out = self.root / "out"
        for key, value in {"ROOT": self.root, "OUT": self.out}.items():
            p = mock.patch.object(device, key, value)
            p.start()
            self.addCleanup(p.stop)
        for path in device.PAYLOAD:
            target = self.root / path
            target.parent.mkdir(exist_ok=True)
            if path.startswith("helper/"):
                target.write_bytes((Path(__file__).resolve().parents[1] / path).read_bytes())
            else:
                # The "binaries" only log invocations, and are never run on Android.
                target.write_bytes(b'#!/bin/sh\necho "$0 $*" >>../invocations\n')
        self.make_build(False)

    def make_build(self, scratch):
        self.hashes = {p: device.sha(self.root / p) for p in device.PAYLOAD}
        (self.out / "install.json").write_text(json.dumps({"sha256": self.hashes, "scratch": scratch}))

    def test_scratch_must_be_explicit(self):
        for flag in [False, True]:
            self.make_build(flag)
            self.assertEqual(device.load_build(flag), self.hashes)
            with self.assertRaisesRegex(SystemExit, "must agree"):
                device.load_build(not flag)

    def test_verify_each_file(self):
        for path in device.PAYLOAD:
            with self.subTest(path=path):
                target = self.root / path
                value = target.read_bytes()
                target.write_bytes(value + b"x")
                with self.assertRaisesRegex(SystemExit, "changed"):
                    device.load_build(False)
                target.write_bytes(value)

    def test_transport_is_pinned(self):
        lines = "demo device model:H632B transport_id:5\nsecond device transport_id:42\n"
        with mock.patch("device.subprocess.check_output", side_effect=["demo\n", lines]):
            self.assertEqual(device.choose_device("adb", "demo"), ["adb", "-t", "5"])
        for listing in ("", "demo offline transport_id:5", lines * 2, "demo device"):
            with mock.patch("device.subprocess.check_output", side_effect=["demo", listing]):
                with self.assertRaises(SystemExit):
                    device.choose_device("adb", None)

    def test_check_has_no_install_steps(self):
        s = device.script("check").split(b"astra_manage() {")[-1]
        self.assertEqual(s.strip(), b"platform\npreflight\n}\nastra_manage </dev/null")

    @mock.patch("device.find_adb", return_value="adb")
    @mock.patch("device.choose_device", return_value=["adb", "-t", "7"])
    def test_failed_preflight_or_apk_stops_install(self, choose, find):
        for step in (1, 2):
            with mock.patch("device.run", side_effect=[None] * (step - 1) + [SystemExit()]) as run:
                with self.assertRaises(SystemExit):
                    device.manage("install")
                self.assertEqual(run.call_count, step)
        with mock.patch("device.run") as run:
            device.manage("install")
            self.assertEqual(run.call_count, 3)
            self.assertEqual(run.call_args_list[1].args[0][3:7], ["install", "--user", "0", "-r"])
            self.assertIn(b"begin_setup\nbase64", run.call_args_list[-1].args[1])
            self.assertTrue(all(call.args[0][:3] == ["adb", "-t", "7"] for call in run.call_args_list))

    def test_invalid_action_cannot_become_shell(self):
        with self.assertRaises(KeyError):
            device.script("unknown")

    def sandbox(self, step, scratch=False, model="H632B", mini=False, expected_status=0):
        bash = shutil.which("bash")
        if os.name == "nt":
            bash = os.environ.get("ASTRA_TEST_BASH")
        if not bash:
            self.skipTest("Set ASTRA_TEST_BASH to Git Bash on Windows or install Bash on Unix")
        # Run the installer in a temporary directory with simulated Android
        # facilities. Override process and mount operations, never use su or adb.
        data = device.script(step, scratch, mini, self.hashes).decode()
        mocks = r'''
home=$PWD
base="$home/public"
boot="$home/boot.sh"
platform() { model=MODEL; }
preflight() { check_boot; }
owner() { echo 12345; }
apk_digest() { echo APK_SHA; }
cmd() { return 1; }
valid_worker() { return 1; }
active() { return 1; }
pidof() { return 1; }
digest() { sha256sum "$1" | cut -d ' ' -f1; }
ours() { [ -d "$base" ] && [ "$(cat "$base/format")" = astra-drives-v1 ]; }
start_worker() {
    check_boot
    trusted_ui
    rm -f "$base/disabled"
    touch "$base/ready"
}
kill() { fail "unexpected signal"; }
'''
        mocks = mocks.replace("MODEL", model).replace("APK_SHA", self.hashes["out/AstraDrives.apk"])
        data = data.replace("astra_manage() {", mocks + "\nastra_manage() {")
        data = data.replace("/system/bin/sh -n incoming", "bash -n incoming").replace("    cd /\n", '    cd "$home"\n')
        result = subprocess.run([bash, "--noprofile", "--norc"], input=data.encode(), cwd=self.root,
                                capture_output=True, timeout=20)
        self.assertEqual(result.returncode, expected_status, result.stderr.decode())
        return result

    def test_install_update_disable_remove(self):
        self.sandbox("after")
        base = self.root / "public"
        self.assertFalse((base / "scratch").exists())
        self.assertTrue((base / "ready").exists())
        for src, name in device.FILES.items():
            target = base / name if name != "startup" else self.root / "boot.sh"
            self.assertEqual(self.hashes[src], hashlib.sha256(target.read_bytes()).hexdigest())
        self.sandbox("disable")
        self.assertTrue((base / "disabled").is_file())
        self.sandbox("enable")
        self.assertFalse((base / "disabled").exists())
        self.make_build(True)
        self.sandbox("after", True)
        self.assertTrue((base / "scratch").is_file())
        self.assertIn("mount prepare", (self.root / "invocations").read_text())
        self.sandbox("remove")
        self.assertFalse((self.root / "boot.sh").exists())
        self.assertFalse(base.exists())

    def test_unfamiliar_startup_file_preserved(self):
        boot = self.root / "boot.sh"
        boot.write_bytes(b"somebody else's startup file")
        self.sandbox("after", expected_status=1)
        self.assertEqual(boot.read_bytes(), b"somebody else's startup file")
        self.assertFalse((self.root / "public").exists())

    def test_mini_requires_explicit_opt_in(self):
        self.sandbox("before", model="H620B", expected_status=1)
        self.sandbox("before", model="H620B", mini=True)


if __name__ == "__main__":
    unittest.main()
