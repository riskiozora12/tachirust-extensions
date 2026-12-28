import hashlib, json, os, re
ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
# All languages (owner order 28 Dec 2026: semua bahasa juga).
ALLOWED_LANGS = {"other", "ps", "eo", "sq", "cv", "es", "gn", "ilo", "bho", "gu", "pl", "lus", "rm", "ee", "kok", "eu", "zu", "mi", "ky", "bg", "ko", "bs", "gl", "sv", "lmo", "hmn", "kk", "is", "lb", "sm", "am", "tl", "dv", "es-419", "fi", "da", "mg", "hu", "sd", "doi", "zh-Hans", "ru", "mt", "th", "sr", "none", "sh", "sn", "fa", "nso", "pa", "ro-MD", "mo", "no", "ar", "ig", "de", "te", "ur", "haw", "all", "es-MX", "co", "zh-Hant", "sa", "sw", "ms", "mr", "et", "pt", "zh-HK", "ts", "ht", "my", "lg", "en", "hr", "ny", "lv", "zh-CN", "es-AR", "vec", "ss", "lo", "ti", "it", "ku", "ta", "ga", "vi", "rw", "ja", "hy", "si", "to", "tr", "mww", "be", "zh-tw", "or", "mn", "ro", "pt-BR", "bn", "fo", "ca", "ko-KR", "br", "jv", "mni", "cy", "ne", "tk", "lt", "as", "sk", "ml", "uk", "mk", "bo", "fil", "kn", "st", "ln", "km", "mai", "la", "so", "zh-TW", "nl", "uz", "fr", "qu", "xh", "el", "tg", "ha", "he", "id", "az", "ceb", "cnr", "yi", "ka", "hi", "zh", "af", "ab", "sl", "yo", "cs"}
PKG_RE = re.compile(r"^eu\.kanade\.tachiyomi\.extension\.[a-z]+\.[a-z0-9]+$")
SLUG_RE = re.compile(r"^[a-z0-9]+$")

def source_id(name, lang, version_id=1):
    key = f"{name.lower()}/{lang}/{version_id}".encode()
    return int.from_bytes(hashlib.md5(key).digest()[:8], "big") & ((1 << 63) - 1)

def find_extensions(root=ROOT):
    out = []
    src = os.path.join(root, "src")
    for lang in sorted(os.listdir(src)) if os.path.isdir(src) else []:
        lang_dir = os.path.join(src, lang)
        if not os.path.isdir(lang_dir):
            continue
        for slug in sorted(os.listdir(lang_dir)):
            meta_path = os.path.join(lang_dir, slug, "extension.json")
            if os.path.isfile(meta_path):
                with open(meta_path, encoding="utf-8") as f:
                    meta = json.load(f)
                meta["_dir"] = os.path.join(lang_dir, slug)
                meta["_meta_path"] = meta_path
                out.append(meta)
    return out

def apk_name(meta):
    return f"tachiyomi-{meta['lang']}.{meta['slug']}-v{meta['libVersion']}.{meta['versionCode']}.apk"
