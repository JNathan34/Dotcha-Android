"""Validate the shipped Android archive without installing or contacting an account."""
from hashlib import sha256
from pathlib import Path
from struct import unpack_from
from zipfile import ZipFile, ZIP_STORED
import os
import re
import subprocess
import sys

project = Path(__file__).resolve().parents[1]
apk = Path(sys.argv[1]) if len(sys.argv) > 1 else project / "dist/Dotcha-1.0.0-S24-Ultra.apk"
sdk = Path(os.environ.get("ANDROID_HOME", Path.home() / "AppData/Local/Android/Sdk"))
tools = sdk / "build-tools/36.0.0"

def run(tool, *args):
    suffix = (".bat" if tool == "apksigner" else ".exe") if os.name == "nt" else ""
    result = subprocess.run([str(tools / (tool + suffix)), *args, str(apk)],
                            check=True, text=True, encoding="utf-8", errors="replace", capture_output=True)
    return result.stdout

def require(test, message):
    if not test:
        raise ValueError(message)

def verify_library(raw):
    require(raw[0:6] == b"\x7fELF\x02\x01" and unpack_from("<H", raw, 18)[0] == 183,
            "Expected little-endian AArch64 ELF64")
    offset = unpack_from("<Q", raw, 32)[0]
    header_size, count = unpack_from("<HH", raw, 54)
    segments = 0
    for i in range(count):
        kind, flags, pos, addr, physical, size, memory, align = unpack_from(
            "<IIQQQQQQ", raw, offset + i * header_size)
        if kind == 1:
            require(align >= 16384 and pos % 16384 == addr % 16384, "Misaligned LOAD segment")
            require(size <= memory and pos + size <= len(raw), "Invalid segment size")
            segments += 1
    require(segments > 0, "No executable LOAD segments")

def verify():
    signature = run("apksigner", "verify", "--verbose", "--print-certs")
    require("v3 scheme (APK Signature Scheme v3): true" in signature and "Number of signers: 1" in signature,
            "Missing APK v3 signature")
    run("zipalign", "-c", "-P", "16", "4")
    info = run("aapt2", "dump", "badging")
    for expected in ("package: name='uk.plexpoint.dotcha'", "application-label:'Dotcha'",
                     "launchable-activity: name='uk.plexpoint.dotcha.MainActivity'",
                     "native-code: 'arm64-v8a'", "minSdkVersion:'33'"):
        require(expected in info, "Missing manifest value " + expected)
    require("application-debuggable" not in info, "Release is debuggable")
    permissions = set(re.findall("uses-permission: name='android.permission.([A-Z_]+)'", info))
    permitted = {"RECORD_AUDIO", "BLUETOOTH", "BLUETOOTH_CONNECT", "INTERNET", "ACCESS_NETWORK_STATE",
                 "MODIFY_AUDIO_SETTINGS", "FOREGROUND_SERVICE", "FOREGROUND_SERVICE_MICROPHONE",
                 "FOREGROUND_SERVICE_CONNECTED_DEVICE", "POST_NOTIFICATIONS", "WAKE_LOCK"}
    require(permissions == permitted, "Unexpected Android permission list " + repr(permissions ^ permitted))
    assets = project / "app/src/main/assets"
    with ZipFile(apk) as archive:
        require(archive.testzip() is None, "CRC check failed")
        members = archive.namelist()
        require(len(set(members)) == len(members), "Duplicate APK entry")
        required = {"libvosk.so", "libjnidispatch.so", "libjingle_peerconnection_so.so", "libdatax_jni_local.so"}
        native = [n for n in members if n.endswith(".so")]
        require(required <= {Path(n).name for n in native}, "Missing speech, WebRTC or DAT library")
        for path in native:
            require(path.startswith("lib/arm64-v8a/"), "Wrong ABI " + path)
            require(archive.getinfo(path).compress_type == ZIP_STORED, "Compressed library " + path)
            try:
                verify_library(archive.read(path))
            except ValueError as exc:
                raise ValueError(path + " " + str(exc)) from exc
        for path in assets.iterdir():
            if not path.is_file():
                continue
            packaged = archive.read("assets/" + path.name)
            require(packaged == path.read_bytes(), "Stale asset " + path.name)
            if path.name == "commands-en.zip":
                require(sha256(packaged).hexdigest() ==
                        "30f26242c4eb449f948e42cb302dd7a686cb29a3423a8367f99ff41780942498",
                        "Unexpected speech model")
        for name in members:
            require(not name.endswith((".p12", ".jks", ".keystore", ".pass", ".mp4", ".wav.orig")),
                    "Unexpected private file or test fixture " + name)
            if name.endswith(".dex"):
                dex = archive.read(name)
                require(b"rtc_demo" not in dex and b"DEMO01" not in dex and b"dat/mockdevice/MockDeviceKit;" not in dex,
                        "Test simulation present in release code")
        require(len([n for n in members if n.endswith(".wav")]) == 6, "Missing notification cues")
    digest = sha256(apk.read_bytes()).hexdigest()
    require(digest == Path(str(apk) + ".sha256").read_text().strip().split()[0], "Checksum file mismatch")
    print("PASS  release application, launcher, permissions, v3 signing, unmodified assets, six cues, no test fixtures")
    print(f"PASS  {len(native)} ARM64 libraries, 16 KiB APK and ELF LOAD alignment")
    print(next(line for line in signature.splitlines() if "certificate SHA-256 digest" in line))
    print(f"{apk.name}  {apk.stat().st_size:,} bytes  SHA256 {digest}")

if __name__ == "__main__":
    verify()
