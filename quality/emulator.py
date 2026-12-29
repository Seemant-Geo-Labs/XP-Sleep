"""Install and run instrumented tests on an explicitly selected, disposable AVD."""
from __future__ import annotations

import argparse
import hashlib
import os
import re
import shutil
import subprocess
from collections.abc import Iterator
from contextlib import contextmanager
from pathlib import Path

from shards import Shards, test_count, validate_execution

PACKAGE = "com.seemantgeolabs.xpsleep"
ROOT = Path(__file__).resolve().parents[1]
APKS = ROOT / "app/build/outputs/apk"
APP = APKS / "debug/app-debug.apk"
TEST = APKS / "androidTest/debug/app-debug-androidTest.apk"
SUPPLEMENT = ROOT / "build/device-coverage"
VOLUME_TIMEOUT = 20


def android_sdk() -> Path:
    sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    return Path(sdk) if sdk else Path.home() / "AppData/Local/Android/Sdk"


def adb_path() -> str:
    return shutil.which("adb") or str(android_sdk() / "platform-tools" / ("adb.exe" if os.name == "nt" else "adb"))


def emulator(serial: str, *, only: bool = False) -> list[str]:
    if not re.fullmatch(r"emulator-\d+", serial):
        raise ValueError("Specify the serial of a disposable test emulator.")
    adb = adb_path()
    devices = subprocess.check_output([adb, "devices"], text=True)
    connected = re.findall(r"^(emulator-\d+)\s+device", devices, re.MULTILINE)
    if serial not in connected:
        raise ValueError(f"{serial} is unavailable.")
    if only and connected != [serial]:
        raise ValueError("Run only the selected test emulator during the Bluetooth test.")
    target = [adb, "-s", serial]
    if subprocess.check_output(target + ["shell", "getprop", "ro.kernel.qemu"], text=True).strip() != "1":
        raise ValueError("The target must be an emulator.")
    return target


def install(target: list[str]) -> None:
    """Check both local files before installing and both installed files before testing."""
    builds = ((APP, PACKAGE, apk_id(APP)), (TEST, PACKAGE + ".test", apk_id(TEST)))
    for apk, package, expected in builds:
        subprocess.run(target + ["install", "-r", str(apk)], check=True, timeout=120)
        output = subprocess.check_output([*target, "shell", "pm", "path", package], text=True, timeout=30)
        # API 26 and recent images use different directory depths. These builds have no splits.
        match = re.fullmatch(r"package:(/data/app/(?:[\w~+=-][\w.~+=-]*/)+base\.apk)", output.strip(), re.ASCII)
        if not match:
            raise RuntimeError(f"Unexpected installed APK path for {package}.")
        path = match[1]
        digest = subprocess.check_output([*target, "shell", "sha256sum", path], text=True, timeout=30)
        if digest.split() != [expected, path]:
            raise RuntimeError(f"The installed package does not match {apk.name}. Reinstall both APKs.")
    wait_for_receivers(target)


def wait_for_receivers(target: list[str]) -> None:
    """Keep initial clock and package broadcasts out of interrupted-alarm tests."""
    sdk = subprocess.check_output([*target, "shell", "getprop", "ro.build.version.sdk"], text=True, timeout=30).strip()
    if sdk == "36":
        result = subprocess.check_output([*target, "shell", "am", "wait-for-broadcast-barrier"], text=True, timeout=150)
        if "Test barrier passed" not in result.splitlines():
            raise RuntimeError("Android did not finish delivering startup broadcasts.")
    elif sdk == "26":
        _wait_for_radio_clock(target)


def _wait_for_radio_clock(target: list[str]) -> None:
    """The Android 8 emulator's second network time update can arrive after BOOT_COMPLETED."""
    automatic = subprocess.check_output([*target, "shell", "settings", "get", "global", "auto_time"], text=True, timeout=30)
    if automatic.strip() != "1":
        return
    alarms = subprocess.check_output([*target, "shell", "dumpsys", "alarm"], text=True, timeout=30)
    elapsed = re.search(r"\bnowELAPSED=(\d+)\b", alarms)
    changes = re.search(r"Num time change events: (\d+)", alarms)
    if not elapsed or not changes:
        raise RuntimeError("Could not read the Android 8 emulator clock state.")
    if int(elapsed[1]) >= 120_000 or int(changes[1]) >= 2:
        return
    # Include existing messages so a time update between dumpsys and logcat still counts.
    command = [*target, "logcat", "-b", "radio", "-m", "2", "-e", "NITZ: end=", "-s", "SST"]
    try:
        messages = subprocess.check_output(command, text=True, timeout=90)
    except subprocess.TimeoutExpired as exc:
        raise RuntimeError("No second network clock update. Retry after two minutes of emulator uptime.") from exc
    if messages.count("NITZ: end=") < 2:
        raise RuntimeError("The Android 8 emulator stopped reporting clock updates.")


def avd_name(target: list[str]) -> str:
    name = subprocess.check_output(target + ["shell", "getprop", "ro.boot.qemu.avd_name"], text=True).strip()
    if name:
        return name
    # Windows adb can double the line breaks. Still require exactly one name and the success line.
    output = subprocess.check_output(target + ["emu", "avd", "name"], text=True)
    reply = [line for line in output.splitlines() if line]
    return reply[0] if len(reply) == 2 and reply[1] == "OK" else ""


def _read_volume(target: list[str], stream: str) -> tuple[int, list[str]]:
    for service in (["cmd", "media_session"], ["media"]):
        command = [*target, "shell", *service, "volume", "--stream", stream]
        try:
            output = subprocess.check_output([*command, "--get"], text=True, stderr=subprocess.STDOUT,
                                             timeout=VOLUME_TIMEOUT)
        except subprocess.CalledProcessError:
            continue
        level = re.search(r"volume is (\d+) in range", output)
        if level:
            return int(level[1]), command
    raise RuntimeError(f"Could not read volume for Android stream {stream}.")


def volume(target: list[str], stream: str) -> int:
    return _read_volume(target, stream)[0]


def set_volume(target: list[str], stream: str, level: int) -> None:
    # Some images return success even when the change was rejected. Verify each write.
    subprocess.run([*target, "shell", "cmd", "audio", "set-volume", stream, str(level)],
                   check=False, stdout=subprocess.DEVNULL, timeout=VOLUME_TIMEOUT)
    actual, command = _read_volume(target, stream)
    if actual == level:
        return
    subprocess.run([*command, "--set", str(level)], check=False, stdout=subprocess.DEVNULL, timeout=VOLUME_TIMEOUT)
    if volume(target, stream) != level:
        raise RuntimeError(f"Could not set Android stream {stream} to {level}.")


@contextmanager
def quiet_audio(target: list[str], requested: bool) -> Iterator[None]:
    """Limit each stream and verify its original level after the test, including on failure."""
    original: dict[str, int] = {}
    try:
        if requested:
            for stream in ("3", "4"):
                original[stream] = volume(target, stream)
                if original[stream] > 1:
                    set_volume(target, stream, 1)
        yield
    finally:
        failures: dict[str, int] = {}
        for stream, level in original.items():
            try:
                if volume(target, stream) != level:
                    set_volume(target, stream, level)
            except (RuntimeError, subprocess.CalledProcessError, subprocess.TimeoutExpired):
                failures[stream] = level
        if failures:
            raise RuntimeError(f"Restore Android stream volumes manually: {failures}")


def apk_id(path: Path) -> str:
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def check_name(supplement: str) -> None:
    if supplement and (supplement.lower().startswith("shard-") or not re.fullmatch(r"[A-Za-z0-9_-]{1,48}", supplement)):
        raise ValueError("Specify a simple name for the additional device run. Names starting with shard- are reserved.")


def coverage_file(identity: str, supplement: str) -> Path:
    primary = ROOT / "build/device.ec"
    stamp = SUPPLEMENT / "apk.sha256"
    tests = SUPPLEMENT / "test.sha256"
    if supplement:
        check_name(supplement)
        if (not primary.is_file() or not stamp.is_file() or stamp.read_text("ascii") != identity
                or not tests.is_file() or tests.read_text("ascii") != apk_id(TEST)):
            raise ValueError("Run the full coverage suite with these APKs before adding device variants.")
        return SUPPLEMENT / f"{supplement}.ec"
    SUPPLEMENT.mkdir(parents=True, exist_ok=True)
    # Retire the previous primary before recording a new APK fingerprint.
    primary.unlink(missing_ok=True)
    for extra in SUPPLEMENT.glob("*.ec"):
        extra.unlink()
    stamp.write_text(identity, encoding="ascii")
    tests.write_text(apk_id(TEST), encoding="ascii")
    return primary


def test_args(classes: str, profile: str) -> list[str]:
    args: list[str] = []
    if profile:
        args += ["-e", "virtualBle", profile]
    if classes:
        if not re.fullmatch(r"\w+(?:#\w+)?(?:,\w+(?:#\w+)?)*", classes):
            raise ValueError("Use comma-separated test class names with optional #method names.")
        args += ["-e", "class", ",".join(f"{PACKAGE}.{name}" for name in classes.split(","))]
    return args


def instrument(target: list[str], options: list[str], log: Path, identity: str) -> bytes:
    args = target + ["shell", "am", "instrument", "-w", *options]
    if identity:
        subprocess.run(target + ["shell", "run-as", PACKAGE, "rm", "-f", "files/coverage.ec"], check=True)
        args += ["-e", "coverage", "true"]
    result = subprocess.run(args + [f"{PACKAGE}.test/androidx.test.runner.AndroidJUnitRunner"],
                            check=False, capture_output=True, timeout=150 if "virtualBle" in options else 3600)
    log.parent.mkdir(parents=True, exist_ok=True)
    log.write_bytes(result.stdout + result.stderr)
    messages = log.read_text(encoding="utf-8", errors="replace")
    print(messages, flush=True)
    if result.returncode or not test_count(messages):
        raise RuntimeError(f"Device verification failed. See {log}.")
    if not identity:
        return b""
    if apk_id(APP) != identity:
        raise RuntimeError("The debug APK changed while the tests were running. Rerun the coverage suite.")
    raw = subprocess.check_output(target + ["exec-out", "run-as", PACKAGE, "cat", "files/coverage.ec"])
    validate_execution(raw)
    return raw


def run_tests(target: list[str], classes: str, coverage: bool, supplement: str = "", profile: str = "") -> None:
    check_name(supplement)
    options = test_args(classes, profile)
    identity = apk_id(APP) if coverage else ""
    tests = apk_id(TEST) if coverage else ""
    destination = coverage_file(identity, supplement) if coverage else None
    if destination and supplement:
        # A failed test process must never leave last run's execution data in the report.
        destination.unlink(missing_ok=True)
    log = ROOT / "build/reports" / (f"device-{supplement}.txt" if supplement else "device.txt")
    raw = instrument(target, options, log, identity)
    if destination:
        if tests != apk_id(TEST):
            raise RuntimeError("The test APK changed during the run. Rerun the coverage suite.")
        destination.write_bytes(raw)


def run_shards(target: list[str], count: int, resume: bool, supplement: str = "") -> None:
    check_name(supplement)
    identity, tests = apk_id(APP), apk_id(TEST)
    device = subprocess.check_output(target + ["shell", "getprop", "ro.build.fingerprint"], text=True).strip()
    suffix = f"-{supplement}" if supplement else ""
    shards = Shards(ROOT / f"build/device-shards{suffix}", count)
    shards.start(f"{identity}\n{tests}\n{target[-1]}\n{device}", resume)
    destination = coverage_file(identity, supplement)
    if supplement:
        destination.unlink(missing_ok=True)
    for index in range(count):
        print(f"Android test shard {index + 1}/{count}", flush=True)
        if shards.completed(index):
            print("Using the completed run with matching APKs.", flush=True)
            continue
        raw = instrument(target, shards.options(index), shards.log(index), identity)
        shards.record(index, raw)
    if tests != apk_id(TEST) or identity != apk_id(APP):
        raise RuntimeError("An APK changed during the suite. Rebuild and run all shards again.")
    total = shards.publish(destination, None if supplement else SUPPLEMENT, ROOT / f"build/reports/device{suffix}.txt")
    print(f"{total} Android tests passed across {count} shards.")


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--avd", required=True, help="Exact AVD name to verify before installing")
    parser.add_argument("--classes", default="")
    parser.add_argument("--coverage", action="store_true")
    parser.add_argument("--supplement", default="", help="Name a separate test log or append matching coverage")
    parser.add_argument("--shards", type=int, choices=range(2, 33), metavar="N", help="Split the full coverage run into 2–32 processes")
    parser.add_argument("--resume", action="store_true", help="Keep successful shards from the same device and APKs")
    parser.add_argument("--quiet-audio", action="store_true", help="Temporarily limit alarm and media volume to 1")
    args = parser.parse_args()
    if args.resume and not args.shards:
        parser.error("--resume requires --shards")
    if args.shards and (not args.coverage or args.classes):
        parser.error("Use --shards with --coverage for the full suite only.")
    if args.classes and args.coverage and not args.supplement:
        parser.error("Use --supplement NAME for a partial coverage run.")
    try:
        check_name(args.supplement)
        if args.supplement and args.coverage:
            coverage_file(apk_id(APP), args.supplement)
    except (ValueError, OSError) as error:
        parser.error(str(error))
    target = emulator(args.serial)
    name = avd_name(target)
    if not name or name != args.avd:
        raise ValueError(f"Expected {args.avd}, found {name!r}. No tests were run.")
    install(target)
    with quiet_audio(target, args.quiet_audio):
        if args.shards:
            run_shards(target, args.shards, args.resume, args.supplement)
        else:
            run_tests(target, args.classes, args.coverage, args.supplement)


if __name__ == "__main__":
    main()
