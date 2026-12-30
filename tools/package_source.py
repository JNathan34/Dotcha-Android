"""Create a deterministic personal source ZIP from the project, without any credentials or build caches."""
from hashlib import sha256
from pathlib import Path
from zipfile import ZipFile, ZipInfo, ZIP_DEFLATED, ZIP_STORED
import re

root = Path(__file__).resolve().parents[1]
out = root / "dist"
version = re.search(r'versionName\s*=\s*"([\d.]+)"', (root / "app/build.gradle.kts").read_text(encoding="utf-8"))[1]
dest = out / f"Dotcha-Android-{version}-source.zip"
files = [
    ".gitattributes", ".gitignore", "README.md", "THIRD_PARTY.md", "gradle.properties",
    "settings.gradle.kts", "app/build.gradle.kts", "build.gradle.kts", "gradlew", "gradlew.bat", "docs/call-sounds.wav",
    "gradle/wrapper/gradle-wrapper.jar", "gradle/wrapper/gradle-wrapper.properties"
]
extensions = {
    "app/src": {".kt", ".xml", ".png", ".js", ".json", ".txt", ".wav", ".mp4", ".zip"},
    "docs": {".md", ".png", ".gif"},
    "tests": {".mjs"},
    "tools": {".py", ".ps1"},
}

def members():
    paths = set(files)
    for folder, allowed in extensions.items():
        for path in (root / folder).rglob("*"):
            if path.is_file() and path.suffix in allowed:
                name = path.relative_to(root).as_posix()
                if path.resolve() != path or path.is_symlink():
                    raise ValueError(f"Unexpected link {name}")
                if path.suffix == ".zip" and name != "app/src/main/assets/commands-en.zip":
                    raise ValueError(f"Unexpected nested archive {name}")
                if any(part.startswith(".") or part in {"build", "dist", "__pycache__"} for part in Path(name).parts):
                    raise ValueError(f"Unexpected path {name}")
                paths.add(name)
    for name in sorted(paths):
        path = root / name
        if path.resolve() != path or not path.is_file():
            raise ValueError(f"Missing project file {name}")
        yield name, path

def main():
    out.mkdir(exist_ok=True)
    prefix = "Dotcha-Android/"
    items = list(members())
    with ZipFile(dest, "w") as z:
        for name, file in items:
            info = ZipInfo(prefix + name)
            info.create_system = 3
            info.external_attr = (0o100755 if name == "gradlew" else 0o100644) << 16
            info.compress_type = ZIP_STORED if file.suffix in {".gif", ".jar", ".mp4", ".png", ".zip"} else ZIP_DEFLATED
            z.writestr(info, file.read_bytes())
    with ZipFile(dest) as z:
        if z.testzip() or len(z.namelist()) != len(items):
            raise ValueError("ZIP verification failed")
        for name, file in items:
            if z.read(prefix + name) != file.read_bytes():
                raise ValueError(f"Archive mismatch {name}")
    digest = sha256(dest.read_bytes()).hexdigest()
    Path(str(dest) + ".sha256").write_text(f"{digest}  {dest.name}\n", encoding="ascii")
    print(f"Verified {dest.name}, {len(items)} files, {dest.stat().st_size:,} bytes, SHA256 {digest}")

if __name__ == "__main__":
    main()
