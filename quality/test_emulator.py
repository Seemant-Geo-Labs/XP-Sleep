"""Verify emulator safeguards and coverage publication without reaching a connected device."""
from __future__ import annotations

import hashlib
import io
import os
import runpy
import subprocess
import sys
from contextlib import redirect_stderr, redirect_stdout
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest import TestCase
from unittest.mock import call, patch

import emulator as runner

SERIAL = "emulator-5576"
TARGET = ["adb", "-s", SERIAL]
SUITE = ["emulator.py", "--serial", SERIAL, "--avd", "XP_Sleep_API36"]
DATA = bytes.fromhex("01 c0 c0") + bytes(1000)
PASS = b"Time: 0.67\nOK (3 tests)\n"


class DeviceTest(TestCase):
    def test_sdk_path_uses_the_selected_sdk_or_platform_tools(self) -> None:
        with patch("shutil.which", return_value="other/adb"):
            self.assertEqual("other/adb", runner.adb_path())
        with patch("shutil.which", return_value=None), patch.dict(os.environ, ANDROID_HOME="", ANDROID_SDK_ROOT=""):
            home = Path.home()
            self.assertEqual(home / "AppData/Local/Android/Sdk/platform-tools", Path(runner.adb_path()).parent)
            os.environ["ANDROID_SDK_ROOT"] = "standby"
            self.assertEqual(Path("standby/platform-tools"), Path(runner.adb_path()).parent)
            os.environ["ANDROID_HOME"] = "selected"
            self.assertEqual(Path("selected/platform-tools"), Path(runner.adb_path()).parent)

    def test_requires_an_online_emulator_and_an_isolated_bluetooth_controller(self) -> None:
        devices = f"List of devices attached\n{SERIAL}\tdevice\nemulator-5554\tdevice\n"
        with patch.object(runner, "adb_path", return_value="adb"), patch("subprocess.check_output") as check:
            self.assertRaises(ValueError, runner.emulator, "phone-123")
            check.assert_not_called()
            check.return_value = f"{SERIAL}\toffline\n"
            self.assertRaisesRegex(ValueError, "unavailable", runner.emulator, SERIAL)
            check.return_value = devices
            self.assertRaisesRegex(ValueError, "only", runner.emulator, SERIAL, only=True)
            check.side_effect = [devices, "0", devices, "1\n", f"{SERIAL}\tdevice", "1"]
            self.assertRaisesRegex(ValueError, "must be an emulator", runner.emulator, SERIAL)
            self.assertEqual(TARGET, runner.emulator(SERIAL))
            self.assertEqual(TARGET, runner.emulator(SERIAL, only=True))
            check.assert_called_with([*TARGET, "shell", "getprop", "ro.kernel.qemu"], text=True)

    def test_install_keeps_existing_data_and_requires_both_apks(self) -> None:
        with patch("subprocess.run") as execute:
            runner.install(TARGET)
            self.assertEqual([call([*TARGET, "install", "-r", str(apk)], check=True)
                              for apk in (runner.APP, runner.TEST)], execute.call_args_list)

    def test_verifies_volume_after_each_command_and_falls_back_if_ignored(self) -> None:
        with patch("subprocess.run") as execute, patch("subprocess.check_output") as read:
            read.return_value = "Permission denied"
            self.assertRaisesRegex(RuntimeError, "stream 4", runner.volume, TARGET, "4")
            read.return_value = "volume is 12 in range [0..15]"
            self.assertEqual(12, runner.volume(TARGET, "3"))
            self.assertRaisesRegex(RuntimeError, "stream 3", runner.set_volume, TARGET, "3", 1)
            self.assertEqual(2, execute.call_count)
            read.side_effect = ["volume is 5 in range [0..15]", "volume is 1 in range [0..15]"]
            runner.set_volume(TARGET, "3", 1)
            self.assertEqual("media_session", execute.call_args.args[0][5])

    def test_quiet_audio_restores_every_changed_stream_even_on_failure(self) -> None:
        with patch.object(runner, "volume") as read, patch.object(runner, "set_volume") as set_level:
            with runner.quiet_audio(TARGET, False):
                read.assert_not_called()
            read.side_effect = [0, 7, 0, 1]
            with self.assertRaisesRegex(ValueError, "aborted"), runner.quiet_audio(TARGET, True):
                raise ValueError("aborted")
            self.assertEqual([call(TARGET, "4", 1), call(TARGET, "4", 7)], set_level.call_args_list)
            read.side_effect = [5, 6, subprocess.CalledProcessError(1, "adb"), 1]
            with self.assertRaisesRegex(RuntimeError, r"\{'3': 5\}"), runner.quiet_audio(TARGET, True):
                set_level.assert_called_with(TARGET, "4", 1)
            set_level.assert_called_with(TARGET, "4", 6)

    def test_class_and_method_selectors_are_qualified_individually(self) -> None:
        args = runner.test_args("A#first,B", "strap")
        self.assertEqual(["-e", "virtualBle", "strap", "-e", "class",
                          f"{runner.PACKAGE}.A#first,{runner.PACKAGE}.B"], args)
        self.assertEqual([], runner.test_args("", ""))
        for bad in ("A,", "#method", "Suite -e test", "a.b.C", "A#b#c"):
            self.assertRaises(ValueError, runner.test_args, bad, "")
        for bad in ("shard-2", "SHARD-x", "bad/name", "a" * 49):
            self.assertRaises(ValueError, runner.run_tests, TARGET, "Test", False, bad)


class RunTest(TestCase):
    def setUp(self) -> None:
        folder = self.enterContext(TemporaryDirectory())
        self.root = Path(folder)
        self.primary = self.root / "build/device.ec"
        self.extras = self.root / "build/device-coverage"
        self.app = self.root / "app.apk"
        self.tests = self.root / "tests.apk"
        self.app.write_bytes(b"a")
        self.tests.write_bytes(b"b")
        self.enterContext(patch.multiple(runner, ROOT=self.root, APP=self.app, TEST=self.tests, SUPPLEMENT=self.extras))
        self.output = self.enterContext(redirect_stdout(io.StringIO()))

    def test_supplement_requires_a_matching_primary_and_new_primary_clears_old_runs(self) -> None:
        key = hashlib.sha256(b"a").hexdigest()
        self.assertEqual(key, runner.apk_id(self.app))
        self.assertRaises(ValueError, runner.coverage_file, key, "ble")
        self.assertEqual(self.primary, runner.coverage_file(key, ""))
        self.primary.write_bytes(DATA)
        extra = runner.coverage_file(key, "ble")
        self.assertEqual(self.extras / "ble.ec", extra)
        extra.write_bytes(DATA)
        self.assertRaises(ValueError, runner.coverage_file, "other", "ble")
        (self.extras / "apk.sha256").unlink()
        self.assertRaises(ValueError, runner.coverage_file, key, "ble")
        runner.coverage_file("other", "")
        self.assertFalse(extra.exists())
        self.assertFalse(self.primary.exists())

    def test_device_results_require_a_clean_exit_and_an_explicit_test_count(self) -> None:
        log = self.root / "build/reports/device-A.txt"
        with patch("subprocess.run") as execute:
            for result, text in ((1, PASS), (0, b""), (0, b"OK (0 tests)")):
                execute.return_value = subprocess.CompletedProcess([], result, text, b"details\xff")
                self.assertRaises(RuntimeError, runner.run_tests, TARGET, "Test", False, "A")
                self.assertEqual(text + b"details\xff", log.read_bytes())
            execute.return_value = subprocess.CompletedProcess([], 0, PASS, b"")
            runner.run_tests(TARGET, "Test", False, "A", "pair")
            self.assertEqual(150, execute.call_args.kwargs["timeout"])
            self.assertIn("virtualBle", execute.call_args.args[0])
            self.assertFalse(self.primary.exists())
            self.assertIn("OK (3 tests)", self.output.getvalue())

    def test_failing_supplement_cannot_reuse_previous_execution_data(self) -> None:
        with patch("subprocess.run") as execute, patch("subprocess.check_output", return_value=DATA) as pull:
            execute.return_value = subprocess.CompletedProcess([], 0, PASS, b"")
            runner.run_tests(TARGET, "", True)
            self.assertEqual(DATA, self.primary.read_bytes())
            self.assertEqual(3600, execute.call_args.kwargs["timeout"])
            self.assertIn("coverage", execute.call_args.args[0])
            self.assertIn("rm", execute.call_args_list[0].args[0])
            runner.run_tests(TARGET, "Test", True, "one")
            extra = self.extras / "one.ec"
            self.assertEqual(DATA, extra.read_bytes())
            pull.return_value = b"invalid"
            self.assertRaisesRegex(RuntimeError, "coverage", runner.run_tests, TARGET, "Test", True, "one")
            self.assertFalse(extra.exists())
            self.assertEqual(DATA, self.primary.read_bytes())
            self.assertRaisesRegex(RuntimeError, "changed", runner.instrument, TARGET, [], self.root / "log", "different")

    def test_shard_resumption_repeats_only_failed_shards_and_checks_both_apks(self) -> None:
        success = subprocess.CompletedProcess([], 0, PASS, b"")
        failed = subprocess.CompletedProcess([], 0, b"FAILURES!!!", b"")
        with patch("subprocess.run") as execute, patch("subprocess.check_output") as read:
            read.side_effect = ["image", DATA, "image", DATA, "image", "image"]
            execute.side_effect = [success, success, success, failed, success, success]
            self.assertRaisesRegex(RuntimeError, "verification failed", runner.run_shards, TARGET, 2, False)
            self.assertFalse(self.primary.exists())
            runner.run_shards(TARGET, 2, True)
            self.assertEqual(6, execute.call_count)
            self.assertEqual(DATA, self.primary.read_bytes())
            self.assertEqual(DATA, (self.extras / "shard-1.ec").read_bytes())
            self.assertIn("6 Android tests passed", self.output.getvalue())
            for changed in (self.tests, self.app):
                original = changed.read_bytes()
                changed.write_bytes(b"changed")
                self.assertRaisesRegex(ValueError, "matching", runner.run_shards, TARGET, 2, True)
                changed.write_bytes(original)

    def test_changing_apk_during_last_shard_prevents_publication(self) -> None:
        def swap_apk(target: list[str], options: list[str], log: Path, identity: str) -> bytes:
            self.assertEqual(TARGET, target)
            self.assertEqual(runner.apk_id(self.app), identity)
            log.write_bytes(PASS)
            if options[-1] == "1":
                self.tests.write_bytes(b"new tests")
            return DATA

        with patch("subprocess.check_output", return_value="image"), patch.object(runner, "instrument", swap_apk):
            self.assertRaisesRegex(RuntimeError, "changed during", runner.run_shards, TARGET, 2, False)
        self.assertFalse(self.primary.exists())


class CommandTest(TestCase):
    def test_invalid_options_fail_before_contacting_adb(self) -> None:
        invalid = [["--resume"], ["--shards", "2"], ["--coverage", "--classes", "Test"],
                   ["--coverage", "--shards", "3", "--supplement", "usage"]]
        with patch.object(runner, "emulator") as connect, redirect_stderr(io.StringIO()):
            for args in invalid:
                with patch.object(sys, "argv", SUITE + args), self.assertRaises(SystemExit) as failure:
                    runner.main()
                self.assertEqual(2, failure.exception.code)
            connect.assert_not_called()

    def test_no_install_until_avd_matches_and_valid_commands_run_once(self) -> None:
        with (patch.object(runner, "emulator", return_value=TARGET), patch.object(runner, "install") as install,
              patch("subprocess.check_output", side_effect=["", "other", "XP_Sleep_API36\n", "XP_Sleep_API36"]),
              patch.object(runner, "run_shards") as split, patch.object(runner, "run_tests") as run,
              patch.object(sys, "argv", SUITE)):
            for _ in range(2):
                self.assertRaises(ValueError, runner.main)
            install.assert_not_called()
            runner.main()
            run.assert_called_once_with(TARGET, "", False, "")
            with patch.object(sys, "argv", SUITE + ["--coverage", "--shards", "4", "--resume"]):
                runner.main()
            split.assert_called_once_with(TARGET, 4, True)
            self.assertEqual([call(TARGET), call(TARGET)], install.call_args_list)

    def test_help_is_available_as_a_standalone_script(self) -> None:
        with (patch.object(sys, "argv", ["emulator.py", "--help"]), redirect_stdout(io.StringIO()) as output,
              self.assertRaises(SystemExit) as result):
            runpy.run_path(runner.__file__, run_name="__main__")
        self.assertEqual(0, result.exception.code)
        self.assertIn("--quiet-audio", output.getvalue())
