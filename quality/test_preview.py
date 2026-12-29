"""Exercise the install checks with small APK fixtures and Android Build Tools output."""
from __future__ import annotations

import io
import os
import runpy
import struct
import subprocess
import sys
from contextlib import redirect_stdout
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest import TestCase
from unittest.mock import patch
from zipfile import ZIP_DEFLATED, ZIP_STORED, ZipFile

import preview

SIGNER = ("Verified using v2 scheme (APK Signature Scheme v2): true\n"
          f"Signer #1 certificate SHA-256 digest: {'ab' * 32}\n")
BADGING = "\n".join([
    "package: name='com.seemantgeolabs.xpsleep' versionCode='2' versionName='0.1.1' compileSdkVersion='36'",
    "launchable-activity: name='com.seemantgeolabs.xpsleep.MainActivity'",
    "minSdkVersion:'26'", "targetSdkVersion:'36'",
    *(f"uses-feature-not-required: name='android.hardware.{item}'" for item in preview.OPTIONAL),
    *(f"uses-permission: name='android.permission.{item}'" for item in preview.ALARM),
    *(f"uses-permission: name='android.permission.FOREGROUND_SERVICE_{item}'"
      for item in ("MICROPHONE", "CONNECTED_DEVICE", "SPECIAL_USE")),
])
FLAGS = "\n".join(f"android:{name}(0x01010000)=false"
                  for name in ("allowBackup", "extractNativeLibs", "fullBackupContent", "usesCleartextTraffic"))
COMPONENTS = {"activity": "AlarmActivity", "service": "AlarmService", "receiver": "AlarmReceiver"}
ACTIONS = ("android.intent.action.LOCKED_BOOT_COMPLETED", "android.intent.action.BOOT_COMPLETED",
           "android.intent.action.MY_PACKAGE_REPLACED", "android.intent.action.TIME_SET",
           "android.intent.action.TIMEZONE_CHANGED", "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED")


def component(kind: str, name: str) -> str:
    mask = "      A: android:foregroundServiceType(0x01010599)=0x00000402\n" if name == "AlarmService" else ""
    return (f"    E: {kind} (line=120)\n"
            f'      A: android:name(0x01010003)="{preview.PACKAGE}.alarms.{name}"\n'
            "      A: android:exported(0x01010010)=false\n"
            "      A: android:directBootAware(0x01010505)=true\n" + mask)


FILTER = "        E: intent-filter (line=121)\n" + "".join(
    f'          E: action (line=122)\n            A: android:name(0x01010003)="{action}"\n' for action in ACTIONS)
TRACKING = ('    E: service (line=95)\n'
            f'      A: android:name(0x01010003)="{preview.PACKAGE}.tracking.TrackingService"\n'
            '      A: android:exported(0x01010010)=false\n'
            '      A: android:foregroundServiceType(0x01010599)=0x40000092\n')
MANIFEST = FLAGS + "\n" + TRACKING + "".join(component(kind, name) for kind, name in COMPONENTS.items()) + FILTER


def library(wide: bool, alignment: int = 16384, address: int = 16384, kind: int = 1) -> bytes:
    size = 56 if wide else 32
    data = bytearray(64 + 2 * size)
    data[:6] = b"\x7fELF\x02\x01" if wide else b"\x7fELF\x01\x01"
    struct.pack_into("<I", data, 32 if wide else 28, 64)
    struct.pack_into("<HH", data, 54 if wide else 42, size, 2)
    struct.pack_into("<I", data, 64 + size, kind)
    if wide:
        struct.pack_into("<QQ24xQ", data, 64 + size + 8, 0, address, alignment)
    else:
        struct.pack_into("<II16xI", data, 64 + size + 4, 0, address, alignment)
    return bytes(data)


class MetadataTest(TestCase):
    def test_requires_app_identity_sdk_support_and_non_debuggable_build(self) -> None:
        preview.check_manifest(BADGING, MANIFEST)
        for value in ("launchable-activity", "package:", "26", "36"):
            self.assertRaisesRegex(ValueError, "metadata", preview.check_manifest, BADGING.replace(value, ""), MANIFEST)
        self.assertRaisesRegex(ValueError, "debugging", preview.check_manifest,
                               BADGING + "\napplication-debuggable", MANIFEST)
        for line in FLAGS.splitlines():
            self.assertRaisesRegex(ValueError, "false", preview.check_manifest, BADGING, MANIFEST.replace(line, ""))
        for permission in preview.FORBIDDEN:
            self.assertRaisesRegex(ValueError, permission, preview.check_manifest, BADGING,
                                   MANIFEST + f'\nandroid:name="android.permission.{permission}"')

    def test_optional_hardware_and_required_alarm_permissions(self) -> None:
        for feature in preview.OPTIONAL:
            entry = f"uses-feature-not-required: name='android.hardware.{feature}'"
            self.assertRaisesRegex(ValueError, "optional", preview.check_manifest, BADGING.replace(entry, ""), MANIFEST)
        for permission in preview.ALARM:
            self.assertRaisesRegex(ValueError, permission, preview.check_manifest,
                                   BADGING.replace(permission, ""), MANIFEST)

    def test_each_alarm_component_must_be_private_and_available_before_unlock(self) -> None:
        preview.check_manifest(BADGING, MANIFEST + component("service", "AnotherService"))
        for kind, name in COMPONENTS.items():
            block = component(kind, name)
            for bad in ("", block.replace("=true", "=false"), block.replace("=false", "=true"),
                        block.replace(f"E: {kind} ", "E: provider "), block.replace(name, name + "Other"),
                        block.replace("android:name", "android:label"),
                        block.replace("android:directBootAware", "android:other"),
                        block + block, block + "      A: android:enabled(0x0101000e)=false\n"):
                self.assertRaisesRegex(ValueError, name, preview.check_manifest, BADGING, MANIFEST.replace(block, bad))

    def test_both_services_need_their_own_foreground_modes(self) -> None:
        alarm = "0x00000402"
        tracking = "0x40000092"
        for name, value, flags in [
                ("AlarmService", alarm, (2, 1024)),
                ("TrackingService", tracking, (2, 16, 128, 0x40000000)),
        ]:
            for flag in flags:
                missing = hex(int(value, 16) ^ flag)
                bad = MANIFEST.replace(value, missing)
                self.assertRaisesRegex(ValueError, name, preview.check_manifest, BADGING, bad)
            self.assertRaisesRegex(ValueError, name, preview.check_manifest, BADGING, MANIFEST.replace(value, ""))
        for bad in ("", TRACKING * 2, TRACKING.replace("=false", "=true"),
                    TRACKING.replace("E: service", "E: activity"),
                    TRACKING.replace("android:exported", "android:enabled")):
            self.assertRaisesRegex(ValueError, "TrackingService", preview.check_manifest, BADGING,
                                   MANIFEST.replace(TRACKING, bad))
        for permission in ("MICROPHONE", "CONNECTED_DEVICE", "SPECIAL_USE"):
            missing_permission = BADGING.replace("FOREGROUND_SERVICE_" + permission, "OTHER")
            self.assertRaisesRegex(ValueError, permission, preview.check_manifest, missing_permission, MANIFEST)

    def test_reports_the_version_of_the_apk_supplied_to_the_checker(self) -> None:
        self.assertEqual("0.1.1 (code 2)", preview.version(BADGING))
        old = BADGING.replace("Code='2'", "Code='1'").replace("0.1.1", "0.1.0")
        self.assertEqual("0.1.0 (code 1)", preview.version(old))
        for bad in ("", BADGING + "\n" + BADGING, BADGING.replace("Code='2'", "Code='0'"), BADGING.replace("0.1.1", ""),
                    BADGING.replace("versionCode", "compileSdkVersion"), BADGING.replace("0.1.1", "0\n1")):
            self.assertRaisesRegex(ValueError, "version", preview.version, bad)

    def test_clock_and_reboot_signals_must_reach_the_alarm_receiver_itself(self) -> None:
        another = component("receiver", "OtherReceiver") + FILTER
        for name in ACTIONS:
            bad = MANIFEST.replace(name, name + "_UNUSED") + another
            self.assertRaisesRegex(ValueError, name, preview.check_manifest, BADGING, bad)
        for kind in ("action", "intent-filter"):
            bad = MANIFEST.replace(f"E: {kind} ", "E: category ") + another
            self.assertRaisesRegex(ValueError, "action", preview.check_manifest, BADGING, bad)
        bad = MANIFEST.replace(FILTER, FILTER.replace("E: intent-filter ", "E: meta-data ")) + another
        self.assertRaisesRegex(ValueError, "action", preview.check_manifest, BADGING, bad)

    def test_one_verified_signer(self) -> None:
        self.assertEqual("ab" * 32, preview.signing_digest(SIGNER))
        self.assertRaisesRegex(ValueError, "v2", preview.signing_digest, SIGNER.replace("true", "false"))
        for output in (SIGNER + SIGNER, SIGNER.replace("ab", "yy"), SIGNER.replace("ab" * 32, "ab" * 31)):
            self.assertRaisesRegex(ValueError, "one signing", preview.signing_digest, output)

    def test_native_program_headers_require_at_least_one_aligned_load(self) -> None:
        for wide in (True, False):
            content = library(wide)
            preview.check_native(content, "valid.so")
            preview.check_native(library(wide, 65536, 65536), "large.so")
            for invalid in (b"", bytes(64), b"\x7fELF\x03" + content[5:], content[:5] + b"\x02" + content[6:],
                            content[:-1], b"\x7fELF\x01\x01" + bytes(58), library(wide, kind=0),
                            library(wide, alignment=4096), library(wide, address=1)):
                self.assertRaisesRegex(ValueError, "bad.so", preview.check_native, invalid, "bad.so")


class PackageTest(TestCase):
    def setUp(self) -> None:
        self.root = Path(self.enterContext(TemporaryDirectory()))
        self.apk = self.root / "app-preview.apk"
        self.assets = self.root / "assets"
        self.assets.mkdir()
        self.entries: dict[str, bytes] = {}
        for name in ("yamnet.tflite", "NOTICE.txt", "Manrope-OFL.txt", "Apache-2.0.txt"):
            data = name.encode("ascii")
            (self.assets / name).write_bytes(data)
            self.entries[f"assets/{name}"] = data
        for abi in preview.ABIS:
            self.entries[f"lib/{abi}/libtensorflowlite_jni.so"] = library("64" in abi)
        self.pack()

    def pack(self, skip: str = "", compress: str = "") -> None:
        with ZipFile(self.apk, "w") as apk:
            for entry, data in self.entries.items():
                if entry != skip:
                    apk.writestr(entry, data, compress_type=ZIP_DEFLATED if entry == compress else ZIP_STORED)

    def test_checks_notices_model_and_each_abi(self) -> None:
        preview.check_contents(self.apk, self.assets)
        for key in self.entries:
            self.pack(skip=key)
            self.assertRaisesRegex(ValueError, "Missing", preview.check_contents, self.apk, self.assets)
        self.pack()
        (self.assets / "yamnet.tflite").write_bytes(b"different model")
        self.assertRaisesRegex(ValueError, "changed asset", preview.check_contents, self.apk, self.assets)

    def test_rejects_compressed_model_and_libraries_and_duplicate_files(self) -> None:
        for name, message in (("assets/yamnet.tflite", "audio model uncompressed"),
                              ("lib/arm64-v8a/libtensorflowlite_jni.so", "Compressed library: lib/arm64-v8a/")):
            self.pack(compress=name)
            self.assertRaisesRegex(ValueError, message, preview.check_contents, self.apk, self.assets)
        self.pack()
        with ZipFile(self.apk, "a") as apk, self.assertWarnsRegex(UserWarning, "Duplicate name"):
            apk.writestr("assets/NOTICE.txt", b"another copy")
        self.assertRaisesRegex(ValueError, "duplicate", preview.check_contents, self.apk, self.assets)

    def test_cli_uses_the_requested_tools_signer_and_apk(self) -> None:
        args = ["preview.py", "--apk", str(self.apk), "--build-tools", str(self.root), "--certificate", "AB" * 32,
                "--sha256", preview.apk_id(self.apk).upper()]
        with (patch.object(sys, "argv", args), patch.dict(os.environ, JAVA_HOME="jdk"),
              patch.object(preview, "ASSETS", self.assets), redirect_stdout(io.StringIO()) as output,
              patch("subprocess.check_output", side_effect=[SIGNER, BADGING, MANIFEST]) as inspect,
              patch("subprocess.run") as align):
            preview.main()
        command = inspect.call_args_list[0].args[0]
        self.assertEqual(Path("jdk/bin"), command[0].parent)
        self.assertEqual(self.root / "lib/apksigner.jar", command[2])
        self.assertEqual(["-c", "-P", "16", "4", self.apk], align.call_args.args[0][1:])
        self.assertTrue(align.call_args.kwargs["check"])
        self.assertIn(preview.apk_id(self.apk), output.getvalue())
        self.assertIn("ab" * 32, output.getvalue())
        self.assertIn("0.1.1 (code 2)", output.getvalue())

    def test_an_unexpected_apk_is_rejected_before_build_tools_run(self) -> None:
        with patch("subprocess.check_output") as inspect:
            for digest in ("", "aa" * 32, preview.apk_id(self.apk)[:-1]):
                self.assertRaisesRegex(ValueError, "APK SHA-256", preview.verify, self.apk, self.root, None, digest)
            inspect.assert_not_called()

    def test_fails_closed_when_the_key_or_apk_changes_or_an_sdk_tool_fails(self) -> None:
        with patch.dict(os.environ, JAVA_HOME=""), patch("subprocess.check_output", return_value=SIGNER) as inspect:
            self.assertRaisesRegex(ValueError, "differs", preview.verify, self.apk, self.root, "ef" * 32)
            self.assertEqual("java", inspect.call_args.args[0][0])
        with (patch.object(preview, "ASSETS", self.assets),
              patch("subprocess.check_output", side_effect=[SIGNER, BADGING, MANIFEST] * 2),
              patch("subprocess.run") as align):
            with patch.object(preview, "apk_id", side_effect=["before", "after"]):
                self.assertRaisesRegex(RuntimeError, "changed", preview.verify, self.apk, self.root, None)
            align.side_effect = subprocess.CalledProcessError(1, "zipalign")
            self.assertRaises(subprocess.CalledProcessError, preview.verify, self.apk, self.root, None)

    def test_help_describes_certificate_verification(self) -> None:
        with (patch.object(sys, "argv", ["preview.py", "--help"]), redirect_stdout(io.StringIO()) as output,
              self.assertRaises(SystemExit) as result):
            runpy.run_path(preview.__file__, run_name="__main__")
        self.assertEqual(0, result.exception.code)
        self.assertIn("--certificate", output.getvalue())
