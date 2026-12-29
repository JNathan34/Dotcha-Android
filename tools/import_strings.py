"""Refresh the translated UI strings from a local incago/Dotcha checkout."""
import json
import pathlib
import re
import sys

root = pathlib.Path(__file__).resolve().parents[1]
source = pathlib.Path(sys.argv[1]) if len(sys.argv) > 1 else root.parent / "Dotcha" / "Dotcha"
assets = root / "app/src/main/assets"

def strings(locale):
    data = (source / f"{locale}.lproj/Localizable.strings").read_text(encoding="utf-8")
    entries = {}
    for line in data.splitlines():
        if not line.strip() or line.startswith("//"):
            continue
        key, value = line.rstrip(";").split(' = ', 1)
        entries[json.loads(key)] = json.loads(value)
    return entries

def adapt(text, lang):
    swaps = {
        "en": ("phone", "Android media controls", "Gallery"),
        "ja": ("スマートフォン", "メディア コントロール", "ギャラリー"),
        "es": ("teléfono", "controles multimedia", "Galería"),
        "ko": ("휴대전화", "미디어 컨트롤", "갤러리"),
        "zh-Hans": ("手机", "媒体控件", "图库"),
    }
    phone, controls, gallery = swaps[lang]
    text = text.replace("iPhone", phone).replace("iOS", "Android")
    for fragment in ["Control Center", "Centro de control", "제어 센터", "コントロールセンター", "控制中心"]:
        text = text.replace(fragment, controls)
    text = text.replace("Save to Photos", "Save to Gallery").replace("to Photos.", "to Gallery.")
    if lang == "en":
        text = (text.replace("on phone until", "on your phone until")
                .replace("a preview to phone for", "a preview to your phone for")
                .replace("even if phone is locked", "even if your phone is locked"))
    return text

english = strings("en")
for lang in ["ko", "es", "ja", "zh-Hans"]:
    original = strings(lang)
    result = {}
    for key, en in english.items():
        if any(x in en for x in ("iOS", "CallKit", "Shortcuts", "Aware", "automation", "hotspot", "iPhone Settings")):
            continue
        result[adapt(en, "en")] = adapt(original[key], lang)
    (assets / f"strings-{lang}.json").write_text(
        json.dumps(result, ensure_ascii=False, indent=2) + "\n", encoding="utf-8"
    )
    print(lang, len(result))
