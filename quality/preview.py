"""Check the optimized XP-Sleep APK with Android Build Tools before installing it."""
from __future__ import annotations

import argparse
import os
import re
import struct
import subprocess
from pathlib import Path
from xml.etree import ElementTree as ET
from zipfile import ZIP_STORED, ZipFile

from emulator import APKS, PACKAGE, ROOT, android_sdk, apk_id

ASSETS = ROOT / "app/src/main/assets"
PREVIEW = APKS / "preview/app-preview.apk"
ABIS = {"arm64-v8a", "armeabi-v7a", "x86", "x86_64"}
OPTIONAL = {"bluetooth", "bluetooth_le", "camera", "camera.autofocus", "location", "microphone",
            "nfc", "sensor.accelerometer"}
FORBIDDEN = {"INTERNET", "ACCESS_NETWORK_STATE", "MANAGE_EXTERNAL_STORAGE", "READ_EXTERNAL_STORAGE",
             "WRITE_EXTERNAL_STORAGE", "READ_CONTACTS"}
ALARM = {"WAKE_LOCK", "VIBRATE", "RECEIVE_BOOT_COMPLETED", "USE_FULL_SCREEN_INTENT", "USE_EXACT_ALARM",
          "SCHEDULE_EXACT_ALARM", "POST_NOTIFICATIONS", "FOREGROUND_SERVICE", "FOREGROUND_SERVICE_MEDIA_PLAYBACK",
          "FOREGROUND_SERVICE_SYSTEM_EXEMPTED"}
TRACKING = {"FOREGROUND_SERVICE_SPECIAL_USE", "FOREGROUND_SERVICE_MICROPHONE", "FOREGROUND_SERVICE_CONNECTED_DEVICE"}
# ServiceInfo.FOREGROUND_SERVICE_TYPE_* flags in aapt2's compiled manifest.
MEDIA_PLAYBACK, CONNECTED_DEVICE, MICROPHONE = 0x02, 0x10, 0x80
SYSTEM_EXEMPTED, SPECIAL_USE = 0x400, 0x40000000
RESTORE_ACTIONS = {"android.intent.action." + name for name in (
    "LOCKED_BOOT_COMPLETED", "BOOT_COMPLETED", "MY_PACKAGE_REPLACED", "TIME_SET", "TIMEZONE_CHANGED",
)} | {"android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED"}
ANDROID_NAME = re.compile(r':name\(0x[0-9a-f]+\)="([^"]+)"')
PRIVATE_DOMAINS = {"root", "database", "sharedpref", "file", "external", "device_root", "device_database",
                   "device_sharedpref", "device_file"}


def receiver_actions(block: str) -> set[str]:
    actions: set[str] = set()
    for section in re.split(r"(?m)^[ \t]*E: (?=(?:intent-filter|meta-data|property)\b)", block)[1:]:
        if section.startswith("intent-filter "):
            for attributes in re.findall(r"E: action [^\n]*\n[ \t]*A: ([^\n]+)", section):
                actions.update(ANDROID_NAME.findall(attributes))
    return actions


def private_component(blocks: list[str], kind: str, name: str) -> str:
    matches = [block for block in blocks if block.startswith(kind + " ") and
               ANDROID_NAME.findall(block.partition("E: ")[0]) == [f"{PACKAGE}.{name}"]]
    if len(matches) != 1:
        raise ValueError(f"Expected one {kind} named {name}.")
    head = matches[0].partition("E: ")[0]
    flags = dict(re.findall(r":(\w+)\(0x[0-9a-f]+\)=(true|false)\b", head))
    if flags.get("exported") != "false" or flags.get("enabled") == "false":
        raise ValueError(f"{name} must be private and enabled.")
    if name.startswith("alarms.") and flags.get("directBootAware") != "true":
        raise ValueError(f"{name} must be available before the first unlock.")
    return matches[0]


def check_components(manifest: str) -> None:
    """Inspect each component separately. A widget's intent filter cannot rearm wake-up alarms."""
    blocks = re.split(r"(?m)^[ \t]*E: (?=(?:activity|service|receiver|provider)\b)", manifest)[1:]
    private_component(blocks, "activity", "alarms.AlarmActivity")
    receiver = private_component(blocks, "receiver", "alarms.AlarmReceiver")
    if missing := RESTORE_ACTIONS - receiver_actions(receiver):
        raise ValueError(f"Missing alarm receiver actions: {', '.join(sorted(missing))}.")
    services = {
        "alarms.AlarmService": MEDIA_PLAYBACK | SYSTEM_EXEMPTED,
        "tracking.TrackingService": SPECIAL_USE | MICROPHONE | CONNECTED_DEVICE | MEDIA_PLAYBACK,
    }
    for name, expected in services.items():
        head = private_component(blocks, "service", name).partition("E: ")[0]
        mask = re.search(r":foregroundServiceType\(0x[0-9a-f]+\)=(0x[0-9a-fA-F]+|\d+)\b", head)
        if not mask or int(mask[1], 0) != expected:
            raise ValueError(f"Unexpected foreground service types for {name}.")


def version(badging: str) -> str:
    releases = re.findall(r"(?m)^package: name='[^'\r\n]+' versionCode='([1-9]\d*)' versionName='([^'\r\n]+)'", badging)
    if len(releases) != 1:
        raise ValueError("Expected one package version in APK metadata.")
    code, name = releases[0]
    return f"{name} (code {code})"


def check_application(manifest: str) -> str:
    """Read the backup reference from the application itself, before any child elements."""
    elements = re.split(r"(?m)^[ \t]*E: ", manifest)[1:]
    matches = [element for element in elements if element.startswith("application ")]
    if len(matches) != 1:
        raise ValueError("Expected one application in the APK manifest.")
    application = matches[0]
    for attribute in ("allowBackup", "fullBackupContent", "usesCleartextTraffic", "extractNativeLibs"):
        if not re.search(rf":{attribute}\(0x[0-9a-f]+\)=false\b", application):
            raise ValueError(f"Expected android:{attribute} to be false.")
    refs = re.findall(r":dataExtractionRules\(0x[0-9a-f]+\)=@(0x[0-9a-f]{8})\b", application)
    if len(refs) != 1:
        raise ValueError("Expected one reference to Android data extraction rules.")
    return refs[0]


def check_manifest(badging: str, manifest: str) -> str:
    expected = (f"package: name='{PACKAGE}'", f"launchable-activity: name='{PACKAGE}.MainActivity'",
                "minSdkVersion:'26'", "targetSdkVersion:'36'")
    for item in expected:
        if item not in badging:
            raise ValueError(f"Missing from APK metadata: {item}.")
    if "application-debuggable" in badging:
        raise ValueError("The preview APK must disable debugging.")
    for permission in FORBIDDEN:
        if f"android.permission.{permission}" in manifest:
            raise ValueError(f"Unexpected permission: {permission}.")
    for permission in ALARM | TRACKING:
        if f"name='android.permission.{permission}'" not in badging:
            raise ValueError(f"Missing alarm or tracking permission: {permission}.")
    for feature in OPTIONAL:
        if f"uses-feature-not-required: name='android.hardware.{feature}'" not in badging:
            raise ValueError(f"Mark {feature} as optional in the manifest.")
    check_components(manifest)
    return check_application(manifest)


def extraction_file(resources: str, reference: str) -> str:
    """Resource shrinking can rename the file. Require one rule set for all device configurations."""
    entries = re.split(r"(?m)^[ \t]*(?:resource|type|Package) ", resources)[1:]
    matches = [entry.strip() for entry in entries if entry.startswith(reference + " ")]
    if len(matches) != 1:
        raise ValueError("Expected one data extraction resource matching the manifest.")
    pattern = re.escape(reference) + r" xml/extraction_rules\s+\(\) \(file\) (res/(?:[\w-]+/)*[\w-]+\.xml) type=XML"
    match = re.fullmatch(pattern, matches[0])
    if not match:
        raise ValueError("Expected a single default XML resource for data extraction rules.")
    return match[1]


def _rule_tree(dump: str) -> ET.Element:
    """Preserve parentage in aapt2's indented XML tree so each exclusion applies to the right transport."""
    document = ET.Element("document")
    stack = [(-1, document)]
    for row in dump.splitlines():
        text = row.lstrip()
        indent = len(row) - len(text)
        while stack[-1][0] >= indent:
            stack.pop()
        parent = stack[-1][1]
        element = re.fullmatch(r"E: ([\w-]+) \(line=\d+\)", text)
        if element:
            stack.append((indent, ET.SubElement(parent, element[1])))
            continue
        attribute = re.fullmatch(r'A: (\w+)="([^"]*)"(?: \(Raw: "[^"]*"\))?', text)
        if not attribute or attribute[1] in parent.attrib:
            raise ValueError("Unexpected entry in the Android data extraction rules.")
        parent.set(attribute[1], attribute[2])
    if len(document) != 1 or document.attrib or document[0].tag != "data-extraction-rules":
        raise ValueError("Missing or ambiguous Android data extraction rules.")
    return document[0]


def check_exclusions(dump: str) -> None:
    rules = _rule_tree(dump)
    if len(rules) != 2 or {node.tag for node in rules} != {"cloud-backup", "device-transfer"}:
        raise ValueError("Specify separate cloud backup and device transfer rules.")
    for group in rules:
        remaining = PRIVATE_DOMAINS.copy()
        for entry in group:
            domain = entry.get("domain", "")
            if entry.tag != "exclude" or len(entry) or entry.get("path") != "." or domain not in remaining:
                raise ValueError(f"Invalid storage exclusion in {group.tag}.")
            remaining.remove(domain)
        if remaining:
            raise ValueError(f"Missing {group.tag} exclusions: {', '.join(sorted(remaining))}.")


def check_native(data: bytes, name: str) -> None:
    """Verify 16 KiB load alignment inside the library, independently of ZIP alignment."""
    if len(data) < 64 or data[:4] != b"\x7fELF" or data[4] not in (1, 2) or data[5] != 1:
        raise ValueError(f"Invalid Android library: {name}.")
    wide = data[4] == 2
    offset, = struct.unpack_from("<Q" if wide else "<I", data, 32 if wide else 28)
    size, count = struct.unpack_from("<HH", data, 54 if wide else 42)
    if size < (56 if wide else 32) or offset + size * count > len(data):
        raise ValueError(f"Invalid program header table: {name}.")
    loads = 0
    for i in range(count):
        base = offset + i * size
        kind, = struct.unpack_from("<I", data, base)
        if kind != 1:
            continue
        if wide:
            at, address, alignment = struct.unpack_from("<QQ24xQ", data, base + 8)
        else:
            at, address, alignment = struct.unpack_from("<II16xI", data, base + 4)
        if alignment < 16384 or (at - address) % 16384:
            raise ValueError(f"Load segment {i} of {name} lacks 16 KiB alignment.")
        loads += 1
    if not loads:
        raise ValueError(f"No loadable segments: {name}.")


def check_contents(path: Path, assets: Path) -> None:
    with ZipFile(path) as apk:
        names = set(apk.namelist())
        if len(names) != len(apk.namelist()):
            raise ValueError("The APK contains duplicate entries.")
        for asset in ("yamnet.tflite", "NOTICE.txt", "Apache-2.0.txt", "Manrope-OFL.txt"):
            key = f"assets/{asset}"
            if key not in names or apk.read(key) != (assets / asset).read_bytes():
                raise ValueError(f"Missing or changed asset: {asset}.")
        font = (assets.parent / "res/font/manrope.ttf").read_bytes()
        if not any(apk.read(entry) == font for entry in names if entry.endswith(".ttf")):
            raise ValueError("Missing or changed Manrope font.")
        if apk.getinfo("assets/yamnet.tflite").compress_type != ZIP_STORED:
            raise ValueError("Keep the audio model uncompressed for memory mapping.")
        for abi in ABIS:
            if f"lib/{abi}/libtensorflowlite_jni.so" not in names:
                raise ValueError(f"Missing on-device inference library for {abi}.")
        for entry in apk.infolist():
            if not entry.filename.endswith(".so"):
                continue
            if entry.compress_type != ZIP_STORED:
                raise ValueError(f"Compressed library: {entry.filename}.")
            check_native(apk.read(entry), entry.filename)


def signing_digest(output: str) -> str:
    if not re.search(r"Verified using v2 scheme .*: true\b", output):
        raise ValueError("Android Build Tools did not verify the APK v2 signature.")
    certificates = re.findall(r"Signer #\d+ certificate SHA-256 digest: ([a-fA-F0-9]{64})\b", output)
    if len(certificates) != 1:
        raise ValueError("Expected one signing certificate.")
    return certificates[0].lower()


def verify(path: Path, tools: Path, expected: str | None, sha256: str | None = None) -> None:
    identity = apk_id(path)
    if sha256 is not None and identity != sha256.lower():
        raise ValueError("The APK SHA-256 digest differs from the expected digest.")
    suffix = ".exe" if os.name == "nt" else ""
    home = os.environ.get("JAVA_HOME")
    java = Path(home) / f"bin/java{suffix}" if home else "java"
    signer = tools / "lib/apksigner.jar"
    output = subprocess.check_output([java, "-jar", signer, "verify", "--verbose", "--print-certs", path],
                                     text=True, encoding="utf8")
    certificate = signing_digest(output)
    if expected is not None and certificate != expected.lower():
        raise ValueError("The APK signing certificate differs from the expected certificate.")
    aapt = tools / f"aapt2{suffix}"
    badging = subprocess.check_output([aapt, "dump", "badging", path], text=True, encoding="utf8")
    manifest = subprocess.check_output([aapt, "dump", "xmltree", path, "--file", "AndroidManifest.xml"],
                                       text=True, encoding="utf8")
    reference = check_manifest(badging, manifest)
    resources = subprocess.check_output([aapt, "dump", "resources", path], text=True, encoding="utf8")
    rules = extraction_file(resources, reference)
    dump = subprocess.check_output([aapt, "dump", "xmltree", path, "--file", rules], text=True, encoding="utf8")
    check_exclusions(dump)
    release = version(badging)
    check_contents(path, ASSETS)
    subprocess.run([tools / f"zipalign{suffix}", "-c", "-P", "16", "4", path], check=True)
    if apk_id(path) != identity:
        raise RuntimeError("The APK changed during verification. Repeat after the build finishes.")
    print(f"Verified {path} ({path.stat().st_size} bytes)")
    print(f"XP-Sleep {release}")
    print(f"Certificate SHA-256: {certificate}")
    print(f"APK SHA-256: {identity}")


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--apk", type=Path, default=PREVIEW)
    parser.add_argument("--build-tools", type=Path, default=android_sdk() / "build-tools/35.0.0")
    parser.add_argument("--certificate", help="Require the SHA-256 signing certificate digest from a trusted build.")
    parser.add_argument("--sha256", help="Require the SHA-256 digest of a specific APK.")
    args = parser.parse_args()
    verify(args.apk, args.build_tools, args.certificate, args.sha256)


if __name__ == "__main__":
    main()
