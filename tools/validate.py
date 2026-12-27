#!/usr/bin/env python3
"""Validate every extension module. English and Indonesian only."""
import os, sys
sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
from tools.common import ALLOWED_LANGS, PKG_RE, SLUG_RE, find_extensions, source_id

def validate(root=None):
    errors = []
    exts = find_extensions(root) if root else find_extensions()
    if not exts:
        errors.append("no extensions found")
    seen_pkg, seen_ids = set(), set()
    for m in exts:
        where = m["_meta_path"]
        for field in ("name", "slug", "pkg", "lang", "versionCode", "libVersion", "contentWarning", "sources"):
            if field not in m:
                errors.append(f"{where}: missing {field}")
        if m.get("lang") not in ALLOWED_LANGS:
            errors.append(f"{where}: lang must be en or id, got {m.get('lang')!r}")
        if not SLUG_RE.match(str(m.get("slug", ""))):
            errors.append(f"{where}: bad slug")
        if not PKG_RE.match(str(m.get("pkg", ""))):
            errors.append(f"{where}: bad pkg {m.get('pkg')!r}")
        if m.get("pkg") in seen_pkg:
            errors.append(f"{where}: duplicate pkg")
        seen_pkg.add(m.get("pkg"))
        if not isinstance(m.get("versionCode"), int) or m["versionCode"] < 1:
            errors.append(f"{where}: versionCode must be >= 1")
        if str(m.get("libVersion")) != "1.6":
            errors.append(f"{where}: libVersion must be 1.6")
        if m.get("contentWarning") not in ("SAFE", "MIXED", "NSFW"):
            errors.append(f"{where}: bad contentWarning")
        if not os.path.isfile(os.path.join(m["_dir"], "icon.png")):
            errors.append(f"{where}: missing icon.png")
        if not os.path.isfile(os.path.join(m["_dir"], "build.gradle.kts")):
            errors.append(f"{where}: missing build.gradle.kts")
        manifest = os.path.join(m["_dir"], "src/main/AndroidManifest.xml")
        if not os.path.isfile(manifest):
            errors.append(f"{where}: missing AndroidManifest.xml")
        else:
            text = open(manifest, encoding="utf-8").read()
            for needle in ("tachiyomi.extension", "tachiyomi.extension.class", "tachiyomix.extensionLib"):
                if needle not in text:
                    errors.append(f"{manifest}: missing {needle}")
        for s in m.get("sources") or []:
            if s.get("lang") not in ALLOWED_LANGS:
                errors.append(f"{where}: source lang must be en or id")
            if not str(s.get("baseUrl", "")).startswith("https://"):
                errors.append(f"{where}: source baseUrl must be https")
            sid = source_id(s["name"], s["lang"], s.get("versionId", 1))
            if sid in seen_ids:
                errors.append(f"{where}: duplicate source id {sid}")
            seen_ids.add(sid)
    return errors

if __name__ == "__main__":
    errs = validate()
    for e in errs:
        print("ERROR", e)
    print(f"{'FAILED' if errs else 'OK'}: {len(find_extensions())} extension(s), {len(errs)} error(s)")
    sys.exit(1 if errs else 0)
