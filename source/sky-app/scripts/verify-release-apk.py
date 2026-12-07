#!/usr/bin/env python3
"""Verify the requested release APK is not a debug/diagnostic build.

Requires Python 3, Android SDK build-tools (aapt and apksigner), and a JDK on PATH.
This is a targeted release guard, not a replacement for tests or device validation.
"""
import argparse
import os
import re
import subprocess
import sys
import zipfile
from pathlib import Path


def fail(message):
    print(f"FAIL: {message}", file=sys.stderr)
    raise SystemExit(1)


def command(args):
    return subprocess.run(args, text=True, stdout=subprocess.PIPE, stderr=subprocess.PIPE, check=False)


def tool(name):
    sdk = os.environ.get("ANDROID_SDK_ROOT") or os.environ.get("ANDROID_HOME")
    if not sdk:
        fail("Set ANDROID_SDK_ROOT or ANDROID_HOME to the Android SDK.")
    tools = Path(sdk) / "build-tools"
    versions = sorted(tools.glob("*"), key=lambda p: tuple(int(x) if x.isdigit() else 0 for x in p.name.split(".")), reverse=True)
    for version in versions:
        path = version / name
        if path.is_file() and os.access(path, os.X_OK):
            return str(path)
    fail(f"Android build-tools executable {name!r} not found under {tools}")


def apk_has_signing_block(path):
    # The v2/v3 APK Signing Block, when present, immediately precedes the ZIP central directory.
    size = path.stat().st_size
    with path.open("rb") as file:
        file.seek(max(0, size - 65557))
        tail = file.read()
        offset = tail.rfind(b"PK\x05\x06")
        if offset < 0 or offset + 22 > len(tail):
            fail("Could not locate ZIP end-of-central-directory record.")
        comment_len = int.from_bytes(tail[offset + 20:offset + 22], "little")
        if offset + 22 + comment_len != len(tail):
            fail("Invalid ZIP end-of-central-directory record.")
        cd_offset = int.from_bytes(tail[offset + 16:offset + 20], "little")
        if cd_offset < 24 or cd_offset > size:
            fail("Invalid ZIP central-directory offset.")
        file.seek(cd_offset - 16)
        return file.read(16) == b"APK Sig Block 42"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", type=Path)
    parser.add_argument("--expect-signed", action="store_true", help="require a valid APK signature; default requires an unsigned APK")
    parser.add_argument("--application-id", default="dev.planetarium.sky")
    parser.add_argument("--version-code", default="13")
    parser.add_argument("--version-name", default="0.8.0")
    args = parser.parse_args()
    if not args.apk.is_file():
        fail(f"APK does not exist: {args.apk}")
    aapt, apksigner = tool("aapt"), tool("apksigner")
    badging = command([aapt, "dump", "badging", str(args.apk)])
    if badging.returncode:
        fail(f"aapt badging failed: {badging.stderr.strip()}")
    first = next((line for line in badging.stdout.splitlines() if line.startswith("package:")), "")
    for key, expected in (("name", args.application_id), ("versionCode", args.version_code), ("versionName", args.version_name)):
        match = re.search(rf"\b{key}='([^']*)'", first)
        if not match or match.group(1) != expected:
            fail(f"{key} mismatch: expected {expected!r}, got {match.group(1) if match else 'missing'!r}")
    if any(line.startswith(("application-debuggable", "application-test-only")) for line in badging.stdout.splitlines()):
        fail("Manifest reports a debuggable or test-only application.")
    manifest = command([aapt, "dump", "xmltree", str(args.apk), "AndroidManifest.xml"])
    if manifest.returncode:
        fail(f"aapt manifest inspection failed: {manifest.stderr.strip()}")
    for line in manifest.stdout.splitlines():
        if re.search(r"android:(debuggable|testOnly)\b", line) and re.search(r"(?:0xffffffff|\btrue\b)", line, re.IGNORECASE):
            fail(f"Forbidden manifest flag: {line.strip()}")
    markers = {
        b"m1_debug": "M1 diagnostic plugin ID", b"m5_debug": "M5 diagnostic plugin ID",
        "Debug 测试脚本".encode(): "diagnostic entry label", "主票测试一".encode(): "test page label",
        b"M1DiagnosticPlugin": "diagnostic class", b"M5TicketDiagnosticPlugin": "ticket diagnostic class",
        b"template_ping": "example plugin task", "示例模块运行正常".encode(): "example plugin",
        b"dev/planetarium/sky/plugin/sample": "example plugin class",
        b"leakcanary": "LeakCanary debug runtime",
    }
    try:
        with zipfile.ZipFile(args.apk) as archive:
            names = archive.namelist()
            if not any(re.fullmatch(r"classes\d*\.dex", name) for name in names):
                fail("APK has no classes.dex files.")
            v1 = any(re.fullmatch(r"META-INF/[^/]+\.(RSA|DSA|EC)", n, re.IGNORECASE) for n in names)
            for name in names:
                lower = name.lower()
                if "leakcanary" in lower:
                    fail(f"Debug runtime file found: {name}")
                # Scan executable code, packaged text, and the compiled resource table.
                if not (lower.endswith((".dex", ".js", ".html", ".xml", ".json", ".arsc"))):
                    continue
                content = archive.read(name)
                for marker, description in markers.items():
                    if marker.lower() in content.lower():
                        fail(f"Found {description} in {name}.")
    except (zipfile.BadZipFile, OSError) as error:
        fail(f"Cannot read APK: {error}")
    v2_or_v3 = apk_has_signing_block(args.apk)
    signature = command([apksigner, "verify", "--verbose", "--print-certs", str(args.apk)])
    if args.expect_signed:
        if signature.returncode != 0:
            fail(f"Signed APK failed verification: {(signature.stderr or signature.stdout).strip()}")
        for line in signature.stdout.splitlines():
            if "certificate SHA-256 digest" in line:
                print(line)
    else:
        if v1 or v2_or_v3 or signature.returncode == 0:
            fail("APK appears signed; expected an unsigned artifact. Check signing configuration.")
        print("Signing: unsigned (cannot install until properly signed).")
    print(f"PASS: {args.application_id} versionCode={args.version_code} versionName={args.version_name}; no known debug/test fixtures found.")
    print("This guard does not establish device behavior, data migration safety, or signing-key compatibility.")


if __name__ == "__main__":
    main()
