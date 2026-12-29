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

    def test_confirmed_volume_change_never_triggers_a_second_write(self) -> None:
        with (patch("subprocess.run") as execute,
              patch("subprocess.check_output", return_value="volume is 3 in range [0..7]") as read):
            runner.set_volume(TARGET, "4", 3)
            execute.assert_called_once_with([*TARGET, "shell", "cmd", "audio", "set-volume", "4", "3"],
                                            check=False, stdout=subprocess.DEVNULL, timeout=20)
            self.assertEqual(1, read.call_count)
            self.assertEqual([*TARGET, "shell", "cmd", "media_session", "volume", "--stream", "4", "--get"],
                             read.call_args.args[0])
            self.assertEqual(20, read.call_args.kwargs["timeout"])

    def test_android_eight_uses_media_when_the_newer_shell_command_is_missing(self) -> None:
        before = "volume is 6 in range [0..7]"
        after = "volume is 1 in range [0..7]"
        with patch("subprocess.run") as execute, patch("subprocess.check_output") as read:
            read.side_effect = [subprocess.CalledProcessError(1, "cmd"), before, "Unknown command: volume", after]
            runner.set_volume(TARGET, "4", 1)
            command = [*TARGET, "shell", "media", "volume", "--stream", "4"]
            self.assertEqual([*command, "--set", "1"], execute.call_args.args[0])
            self.assertEqual(20, execute.call_args.kwargs["timeout"])
            self.assertEqual([*command, "--get"], read.call_args.args[0])
            self.assertTrue(all(invocation.kwargs.get("timeout") == 20 for invocation in read.call_args_list))
            self.assertEqual(4, read.call_count)
            read.side_effect = ["Unknown command", before, "Unknown command", before]
            self.assertRaisesRegex(RuntimeError, "stream 4", runner.set_volume, TARGET, "4", 1)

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

    def test_a_stalled_media_service_cannot_prevent_restoring_the_alarm_volume(self) -> None:
        with patch.object(runner, "volume") as read, patch.object(runner, "set_volume") as set_level:
            read.side_effect = [5, 6, subprocess.TimeoutExpired("adb", 20), 1]
            with self.assertRaisesRegex(RuntimeError, r"\{'3': 5\}"), runner.quiet_audio(TARGET, True):
                self.assertEqual([call(TARGET, "3", 1), call(TARGET, "4", 1)], set_level.call_args_list)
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

    def test_install_keeps_existing_data_and_confirms_both_apks_on_the_emulator(self) -> None:
        app = f"/data/app/~~u5-==/{runner.PACKAGE}-Jx==/base.apk"
        tests = f"/data/app/{runner.PACKAGE}.test-_nA==/base.apk"
        results = [f"package:{app}\r\n", f"{runner.apk_id(self.app)}  {app}\n",
                   f"package:{tests}\n", f"{runner.apk_id(self.tests)}  {tests}\n", "36\n", "Test barrier passed\n"]
        with patch("subprocess.run") as execute, patch("subprocess.check_output", side_effect=results) as read:
            runner.install(TARGET)
            self.assertEqual([call([*TARGET, "install", "-r", str(apk)], check=True, timeout=120)
                              for apk in (self.app, self.tests)], execute.call_args_list)
            commands = [["pm", "path", runner.PACKAGE], ["sha256sum", app],
                        ["pm", "path", runner.PACKAGE + ".test"], ["sha256sum", tests]]
            commands.append(["getprop", "ro.build.version.sdk"])
            expected = [call([*TARGET, "shell", *args], text=True, timeout=30) for args in commands]
            expected.append(call([*TARGET, "shell", "am", "wait-for-broadcast-barrier"], text=True, timeout=150))
            self.assertEqual(expected, read.call_args_list)
            self.tests.unlink()
            execute.reset_mock()
            self.assertRaises(FileNotFoundError, runner.install, TARGET)
            execute.assert_not_called()

    def test_android_sixteen_finishes_boot_and_package_broadcasts_before_testing(self) -> None:
        with patch("subprocess.check_output") as read:
            read.side_effect = ["36", "Waiting for receiver…\nTest barrier passed\n"]
            runner.wait_for_receivers(TARGET)
            for bad in ("", "Unknown command", "Broadcast barrier timed out"):
                read.side_effect = ["36", bad]
                self.assertRaisesRegex(RuntimeError, "broadcasts", runner.wait_for_receivers, TARGET)
            read.side_effect = ["35"]
            runner.wait_for_receivers(TARGET)

    def test_android_eight_clock_change_cannot_restart_interrupted_playback_mid_test(self) -> None:
        clock = "  nowRTC=123 nowELAPSED=47171\n  Num time change events: 1\n"
        updates = "SST: NITZ: end=34540 dur=5\nSST: NITZ: end=54560 dur=4\n"
        with patch("subprocess.check_output") as read:
            read.side_effect = ["26", "1", clock, updates]
            runner.wait_for_receivers(TARGET)
            self.assertEqual([
                call([*TARGET, "shell", "getprop", "ro.build.version.sdk"], text=True, timeout=30),
                call([*TARGET, "shell", "settings", "get", "global", "auto_time"], text=True, timeout=30),
                call([*TARGET, "shell", "dumpsys", "alarm"], text=True, timeout=30),
                call([*TARGET, "logcat", "-b", "radio", "-m", "2", "-e", "NITZ: end=", "-s", "SST"],
                     text=True, timeout=90),
            ], read.call_args_list)
            for result in ("", updates.splitlines()[0], subprocess.TimeoutExpired("logcat", 90)):
                read.side_effect = ["26", "1", clock, result]
                self.assertRaisesRegex(RuntimeError, "clock", runner.wait_for_receivers, TARGET)

    def test_android_eight_leaves_a_settled_or_manually_set_clock_untouched(self) -> None:
        with patch("subprocess.check_output") as read:
            for data in ("nowELAPSED=120000\nNum time change events: 1", "nowELAPSED=55000\nNum time change events: 2"):
                read.side_effect = ["26\n", "1\n", data]
                runner.wait_for_receivers(TARGET)
            read.side_effect = ["26", "0"]
            runner.wait_for_receivers(TARGET)
            for bad in ("", "nowELAPSED=47000", "Num time change events: 0"):
                read.side_effect = ["26", "1", bad]
                self.assertRaisesRegex(RuntimeError, "clock", runner.wait_for_receivers, TARGET)

    def test_install_requires_a_single_valid_base_apk_path_before_reading_the_file(self) -> None:
        base = "package:/data/app/folder/base.apk"
        with patch("subprocess.run"), patch("subprocess.check_output") as read:
            for bad in ("", "/data/app/folder/base.apk", "package:/storage/emulated/0/base.apk",
                        "package:/data/app/more;files/base.apk", "package:/data/app/../base.apk",
                        "package:/data/app/folder/split.apk", f"{base}\n{base}"):
                read.reset_mock()
                read.return_value = bad
                self.assertRaisesRegex(RuntimeError, "path", runner.install, TARGET)
                read.assert_called_once_with([*TARGET, "shell", "pm", "path", runner.PACKAGE], text=True, timeout=30)

    def test_install_rejects_an_old_or_incomplete_app_or_test_package(self) -> None:
        app = "/data/app/app/base.apk"
        tests = "/data/app/tests/base.apk"
        good = f"{runner.apk_id(self.app)}  {app}"
        with patch("subprocess.run"), patch("subprocess.check_output") as read:
            for answer in ("", "Permission denied", good[:-1], f"{runner.apk_id(self.tests)}  {app}"):
                read.side_effect = [f"package:{app}", answer]
                self.assertRaisesRegex(RuntimeError, "app.apk", runner.install, TARGET)
            read.side_effect = [f"package:{app}", good, f"package:{tests}", f"{runner.apk_id(self.app)}  {tests}"]
            self.assertRaisesRegex(RuntimeError, "tests.apk", runner.install, TARGET)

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
        self.tests.write_bytes(b"updated")
        self.assertRaises(ValueError, runner.coverage_file, key, "ble")
        self.tests.write_bytes(b"b")
        (self.extras / "test.sha256").unlink()
        self.assertRaises(ValueError, runner.coverage_file, key, "ble")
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

    def test_changing_tests_during_an_unsharded_run_prevents_publication(self) -> None:
        def change_tests(target: list[str], options: list[str], log: Path, identity: str) -> bytes:
            self.tests.write_bytes(b"new tests")
            return DATA

        with patch.object(runner, "instrument", change_tests):
            self.assertRaisesRegex(RuntimeError, "test APK changed", runner.run_tests, TARGET, "", True)
        self.assertFalse(self.primary.exists())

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

    def test_second_device_keeps_original_runs_and_publishes_only_after_all_shards_pass(self) -> None:
        first = DATA + b"primary 0"
        second = DATA + b"primary 1"
        success = subprocess.CompletedProcess([], 0, PASS, b"")
        failed = subprocess.CompletedProcess([], 0, b"FAILURES!!!", b"")
        with patch("subprocess.run") as execute, patch("subprocess.check_output") as read:
            read.side_effect = ["image", first, second, "other image", DATA, "other image", DATA + b"2", "other image"]
            execute.side_effect = [success] * 7 + [failed, success, success]
            runner.run_shards(TARGET, 2, False)
            primary_log = (self.root / "build/reports/device.txt").read_bytes()
            additional = self.extras / "api26.ec"
            additional.write_bytes(DATA + b"old")
            self.assertRaisesRegex(RuntimeError, "verification failed", runner.run_shards, TARGET, 2, False, "api26")
            self.assertFalse(additional.exists())
            self.assertEqual(first, self.primary.read_bytes())
            self.assertEqual(second, (self.extras / "shard-1.ec").read_bytes())
            runner.run_shards(TARGET, 2, True, "api26")
            self.assertEqual(10, execute.call_count)
            self.assertEqual(DATA + DATA + b"2", additional.read_bytes())
            self.assertEqual(first, self.primary.read_bytes())
            self.assertEqual(second, (self.extras / "shard-1.ec").read_bytes())
            self.assertIn("Passed: 6 tests", (self.root / "build/reports/device-api26.txt").read_text("utf8"))
            self.assertEqual(primary_log, (self.root / "build/reports/device.txt").read_bytes())
            self.assertRaisesRegex(ValueError, "matching", runner.run_shards, TARGET, 2, True, "other")
            self.assertTrue(additional.is_file())

    def test_even_a_sharded_supplement_needs_a_safe_name_and_a_complete_primary(self) -> None:
        args = SUITE + ["--coverage", "--shards", "2", "--supplement"]
        with patch.object(runner, "emulator") as connect, redirect_stderr(io.StringIO()):
            for invalid in ["api26", "../other", "shard-0", "Shard-31"]:
                with patch.object(sys, "argv", args + [invalid]), self.assertRaises(SystemExit) as result:
                    runner.main()
                self.assertEqual(2, result.exception.code)
            connect.assert_not_called()
        runner.coverage_file(runner.apk_id(self.app), "").write_bytes(DATA)
        with (patch.object(sys, "argv", args + ["api26"]), patch.object(runner, "emulator", return_value=TARGET),
              patch.object(runner, "avd_name", return_value="XP_Sleep_API36"), patch.object(runner, "install"),
              patch.object(runner, "run_shards") as run):
            runner.main()
            run.assert_called_once_with(TARGET, 2, False, "api26")


class CommandTest(TestCase):
    def test_invalid_options_fail_before_contacting_adb(self) -> None:
        invalid = [["--resume"], ["--shards", "2"], ["--coverage", "--classes", "Test"],
                   ["--coverage", "--shards", "3", "--supplement", "usage"]]
        invalid.append(["--coverage", "--shards", "3", "--classes", "Test", "--supplement", "usage"])
        with (patch.object(runner, "emulator") as connect, redirect_stderr(io.StringIO()),
              patch.object(runner, "APP", Path("unavailable.apk"))):
            for args in invalid:
                with patch.object(sys, "argv", SUITE + args), self.assertRaises(SystemExit) as failure:
                    runner.main()
                self.assertEqual(2, failure.exception.code)
            connect.assert_not_called()

    def test_no_install_until_avd_matches_and_valid_commands_run_once(self) -> None:
        with (patch.object(runner, "emulator", return_value=TARGET), patch.object(runner, "install") as install,
              patch("subprocess.check_output", side_effect=["", "KO: unavailable", "other", "XP_Sleep_API36\n", "XP_Sleep_API36"]),
              patch.object(runner, "run_shards") as split, patch.object(runner, "run_tests") as run,
              patch.object(sys, "argv", SUITE)):
            for _ in range(2):
                self.assertRaises(ValueError, runner.main)
            install.assert_not_called()
            runner.main()
            run.assert_called_once_with(TARGET, "", False, "")
            with patch.object(sys, "argv", SUITE + ["--coverage", "--shards", "4", "--resume"]):
                runner.main()
            split.assert_called_once_with(TARGET, 4, True, "")
            self.assertEqual([call(TARGET), call(TARGET)], install.call_args_list)

    def test_older_system_images_require_a_confirmed_avd_name_from_the_emulator(self) -> None:
        options = ["emulator.py", "--serial", SERIAL, "--avd", "XP_Sleep_API26"]
        with (patch.object(runner, "emulator", return_value=TARGET), patch.object(runner, "install") as install,
              patch("subprocess.check_output") as read, patch.object(runner, "run_tests") as run,
              patch.object(sys, "argv", options)):
            for name in ("", "other\nOK", "XP_Sleep_API26\nKO", "XP_Sleep_API26\nother\nOK", "XP_Sleep_API26",
                         "XP_Sleep_API26\n\nKO\n\n", "XP_Sleep_API26\n\nother\n\nOK\n\n", "XP_Sleep_API26\nOK\nKO"):
                read.side_effect = ["", name]
                self.assertRaises(ValueError, runner.main)
            install.assert_not_called()
            read.side_effect = ["\n", "XP_Sleep_API26\r\nOK\r\n"]
            runner.main()
            read.assert_called_with([*TARGET, "emu", "avd", "name"], text=True)
            install.assert_called_once_with(TARGET)
            run.assert_called_once_with(TARGET, "", False, "")

    def test_windows_console_line_endings_still_identify_the_selected_emulator(self) -> None:
        # Windows adb can write CR CR LF. Python's subprocess text mode reads it as two newlines.
        with patch("subprocess.check_output") as read:
            for newline in ("\n", "\r\n", "\r\r\n", "\n\n"):
                read.side_effect = ["", f"XP_Sleep_API26{newline}OK{newline}"]
                self.assertEqual("XP_Sleep_API26", runner.avd_name(TARGET))
                read.assert_called_with([*TARGET, "emu", "avd", "name"], text=True)

    def test_help_is_available_as_a_standalone_script(self) -> None:
        with (patch.object(sys, "argv", ["emulator.py", "--help"]), redirect_stdout(io.StringIO()) as output,
              self.assertRaises(SystemExit) as result):
            runpy.run_path(runner.__file__, run_name="__main__")
        self.assertEqual(0, result.exception.code)
        self.assertIn("--quiet-audio", output.getvalue())
