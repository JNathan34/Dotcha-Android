"""Sync launcher resources from the native Canvas output of PetArtworkTest.
The APK and offline rebuild use the committed files, without a test dependency.
"""
from pathlib import Path
import re
import shutil

root = Path(__file__).resolve().parents[1]
main = root / 'app/src/main'
manifest = main / "AndroidManifest.xml"
source = root / 'app/build/pets/launcher'
files = sorted(source.glob("pet_*.png"))
if len(files) != 119:
    raise SystemExit("Run :app:testDebugUnitTest --tests '*PetArtworkTest' first")

aliases = []
for image in files:
    name = image.stem
    if not re.fullmatch(r"pet_[a-z]+_[a-z]+", name):
        raise ValueError(name)
    shutil.copyfile(image, main / "res/drawable-nodpi" / (name + '_art.png'))
    icon = main / 'res/mipmap-anydpi' / (name + '.xml')
    inset = "pet_wide_inset" if name.startswith("pet_moth_") else "pet_inset"
    icon.write_text(f'''<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@color/icon_background" />
    <foreground><inset android:drawable="@drawable/{name}_art" android:inset="@fraction/{inset}" /></foreground>
</adaptive-icon>
''', encoding='utf8', newline='\n')
    aliases.append(f'''        <activity-alias android:name=".icons.{name}" android:targetActivity=".DotchaActivity"
            android:icon="@mipmap/{name}" android:enabled="false" android:exported="true">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
        </activity-alias>''')
start = '        <!-- BEGIN PET ALIASES -->'
end = '        <!-- END PET ALIASES -->'
text = manifest.read_text(encoding='utf8')
assert text.count(start) == text.count(end) == 1
manifest.write_text(text[:text.index(start)] + '\n'.join([start, *aliases, end]) +
                    text[text.index(end) + len(end):], encoding='utf8', newline='\n')
print(f"Synced {len(files)} launcher alternatives")
