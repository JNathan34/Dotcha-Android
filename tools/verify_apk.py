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
build = (project / "app/build.gradle.kts").read_text(encoding="utf-8")
version = re.search(r'versionName\s*=\s*"([\d.]+)"', build)[1]
version_code = re.search(r'versionCode\s*=\s*(\d+)', build)[1]
apk = Path(sys.argv[1]) if len(sys.argv) > 1 else project / f"dist/Dotcha-{version}-S24-Ultra.apk"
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

def verify_launchers(manifest):
    """aapt2 badging omits aliases. Verify the actual compiled launcher filters."""
    base = 'uk.plexpoint.dotcha.'
    available = {base + 'icons.' + p.stem.removesuffix('_art') for p in
                 (project / 'app/src/main/res/drawable-nodpi').glob('pet_*_art.png')}
    available.add(base + 'MainActivity')
    require(len(available) == 120, 'Unexpected pet icon set')
    icons, names, enabled = set(), set(), set()
    entries = re.split(r'\n(?= {10}E: )', manifest)
    concrete = False
    for entry in entries:
        kind = entry.strip().split(' ', 2)[:2]
        if kind not in (['E:', 'activity-alias'], ['E:', 'activity']):
            continue
        name = re.search(r'android:name\([^)]+\)="([^"]+)"', entry)
        require(name, 'Activity with no name')
        component = name[1]
        if component == base + 'DotchaActivity':
            concrete = '"dotglasses"' in entry and 'android.intent.action.VIEW' in entry
        if 'android.intent.category.LAUNCHER' not in entry:
            continue
        require(component in available and component not in names, 'Unexpected launcher ' + component)
        require(kind[-1] == 'activity-alias' and 'android.intent.action.MAIN' in entry and
                re.search(r'android:targetActivity\([^)]+\)="uk\.plexpoint\.dotcha\.DotchaActivity"', entry) and
                re.search(r'android:exported\([^)]+\)=true', entry), 'Invalid launcher ' + component)
        icon = re.search(r'android:icon\([^)]+\)=@(0x[\da-f]+)', entry)
        require(icon and icon[1] not in icons, 'Repeated or absent launcher icon')
        names.add(component)
        icons.add(icon[1])
        if not re.search(r'android:enabled\([^)]+\)=false', entry):
            enabled.add(component)
    require(concrete and names == available and enabled == {base + 'MainActivity'},
            'Launcher aliases or Meta callback missing')
    print('PASS  120 launcher icons, 1 enabled default, always-on activity and Meta callback')

def verify():
    signature = run("apksigner", "verify", "--verbose", "--print-certs")
    require("v3 scheme (APK Signature Scheme v3): true" in signature and "Number of signers: 1" in signature,
            "Missing APK v3 signature")
    run("zipalign", "-c", "-P", "16", "4")
    info = run("aapt2", "dump", "badging")
    for expected in ("package: name='uk.plexpoint.dotcha'", "application-label:'Dotcha'",
                     f"versionCode='{version_code}' versionName='{version}'",
                     "native-code: 'arm64-v8a'", "minSdkVersion:'33'"):
        require(expected in info, "Missing manifest value " + expected)
    require("application-debuggable" not in info, "Release is debuggable")
    permissions = set(re.findall("uses-permission: name='android.permission.([A-Z_]+)'", info))
    permitted = {"RECORD_AUDIO", "BLUETOOTH", "BLUETOOTH_CONNECT", "INTERNET", "ACCESS_NETWORK_STATE",
                 "MODIFY_AUDIO_SETTINGS", "FOREGROUND_SERVICE", "FOREGROUND_SERVICE_MICROPHONE",
                 "FOREGROUND_SERVICE_CONNECTED_DEVICE", "POST_NOTIFICATIONS", "WAKE_LOCK",
                 "RECEIVE_BOOT_COMPLETED", "REQUEST_INSTALL_PACKAGES", "UPDATE_PACKAGES_WITHOUT_USER_ACTION"}
    require(permissions == permitted, "Unexpected Android permission list " + repr(permissions ^ permitted))
    manifest = run("aapt2", "dump", "xmltree", "--file", "AndroidManifest.xml")
    verify_launchers(manifest)
    service = next((s.split("E: ", 1)[0] for s in manifest.split("E: service")[1:]
                    if '"uk.plexpoint.dotcha.CallService"' in s.split("E: ", 1)[0]), "")
    require(re.search(r"android:stopWithTask\([^)]*\)=false", service),
            "Glasses standby must survive removal from Recents")
    require(re.search(r"android:foregroundServiceType\([^)]*\)=0x0*90\b", service),
            "Missing connected-device or microphone foreground service type")
    for component in ("uk.plexpoint.dotcha.ReleaseJob", "uk.plexpoint.dotcha.UpdateResult",
                      "uk.plexpoint.dotcha.UpdateReplaced", "android.permission.BIND_JOB_SERVICE",
                      "android.intent.action.MY_PACKAGE_REPLACED"):
        require(component in manifest, "Missing updater component " + component)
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
        release_client = False
        account_link = False
        missing_features = {b"ClipRecorder", b"AndroidClip", b"GalleryMedia", b"PictureFile", b"CameraScreensKt"}
        for name in members:
            require(not name.endswith((".p12", ".jks", ".keystore", ".pass", ".mp4", ".wav.orig")),
                    "Unexpected private file or test fixture " + name)
            if name.endswith(".dex"):
                dex = archive.read(name)
                missing_features = {feature for feature in missing_features
                                    if b"Luk/plexpoint/dotcha/" + feature + b";" not in dex}
                require(b"Glasses remote standby ended" not in dex, "Obsolete Recents reminder in DEX")
                release_client |= b"https://api.github.com/repos/JNathan34/Dotcha-Android/releases" in dex
                account_link |= b"https://chatgpt.com/auth/login_with?callback_path=%2F\0" in dex
                require(b"https://chatgpt.com/auth/login\0" not in dex, "Obsolete dialog sign-in URL in DEX")
                require(not any(marker in dex for marker in (
                    b"github.com/settings/personal-access-tokens", b"github_pat_",
                    b"Create a read-only token", b"Private GitHub access", b"Fine-grained token",
                    b"uk/plexpoint/dotcha/AndroidUpdateAccess;", b"uk/plexpoint/dotcha/UpdateAccess;"
                )), "Obsolete private release setup in DEX")
                require(not re.search(rb'github_pat_[A-Za-z0-9_]{40,}|gh[pousr]_[A-Za-z0-9]{30,}', dex),
                        "Unexpected GitHub credential in DEX")
                require(b"rtc_demo" not in dex and b"DEMO01" not in dex and b"dat/mockdevice/MockDeviceKit;" not in dex,
                        "Test simulation present in release code")
        require(release_client, "Missing release API endpoint in DEX")
        require(account_link, "Missing full-page OpenAI sign-in link in DEX")
        require(not missing_features, "Missing camera or picture features " + repr(missing_features))
        require(b"Fine-grained token" not in archive.read("assets/android-strings.json"),
                "Obsolete private update fields in bundled translations")
        require(len([n for n in members if n.endswith(".wav")]) == 6, "Missing notification cues")
    digest = sha256(apk.read_bytes()).hexdigest()
    require(digest == Path(str(apk) + ".sha256").read_text().strip().split()[0], "Checksum file mismatch")
    print("PASS  release application, launcher, permissions, v3 signing, unmodified assets, six cues, no test fixtures")
    print("PASS  full-page OpenAI sign-in link and public update feed")
    print("PASS  foreground standby, camera, video recorder, Gallery and picture editor")
    print(f"PASS  {len(native)} ARM64 libraries, 16 KiB APK and ELF LOAD alignment")
    print(next(line for line in signature.splitlines() if "certificate SHA-256 digest" in line))
    print(f"{apk.name}  {apk.stat().st_size:,} bytes  SHA256 {digest}")

if __name__ == "__main__":
    verify()
