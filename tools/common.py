import hashlib, json, os, re
ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ALLOWED_LANGS = {"en", "id"}
PKG_RE = re.compile(r"^eu\.kanade\.tachiyomi\.extension\.(en|id)\.[a-z0-9]+$")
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
