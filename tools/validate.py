#!/usr/bin/env python3
"""Validate every extension module. English and Indonesian only."""
import glob, hashlib, os, re, struct, sys
sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
from tools.common import ALLOWED_LANGS, PKG_RE, SLUG_RE, find_extensions, source_id

def validate(root=None):
    errors = []
    exts = find_extensions(root) if root else find_extensions()
    if not exts:
        errors.append("no extensions found")
    seen_pkg, seen_ids, seen_icons = set(), set(), {}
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
        # Wajib icon semua sumber: one source per extension APK, because the
        # host shows the extension icon for every source inside it. Bundling
        # several sites in one APK makes them share one generic icon.
        if len(m.get("sources") or []) != 1:
            errors.append(f"{where}: exactly 1 source per extension required (own site-logo icon)")
        icon_path = os.path.join(m["_dir"], "icon.png")
        if not os.path.isfile(icon_path):
            errors.append(f"{where}: missing icon.png")
        else:
            data = open(icon_path, "rb").read()
            if data[:8] != b"\x89PNG\r\n\x1a\n" or struct.unpack(">II", data[16:24]) != (256, 256):
                errors.append(f"{where}: icon.png must be 256x256 PNG")
            digest = hashlib.md5(data).hexdigest()
            src_name = (m.get("sources") or [{}])[0].get("name")
            if digest in seen_icons and seen_icons[digest] != src_name:
                errors.append(f"{where}: icon.png duplicates {seen_icons[digest]} (each source needs its own site logo)")
            seen_icons[digest] = src_name
            for dpi in ("mdpi", "hdpi", "xhdpi", "xxhdpi", "xxxhdpi"):
                if not os.path.isfile(os.path.join(m["_dir"], "src/main/res", f"mipmap-{dpi}", "ic_launcher.png")):
                    errors.append(f"{where}: missing mipmap-{dpi}/ic_launcher.png")
        if not os.path.isfile(os.path.join(m["_dir"], "build.gradle.kts")):
            errors.append(f"{where}: missing build.gradle.kts")
        else:
            # Host lock (27 Dec 2026): every extension must bundle the
            # hostlock lib and reach HostLock.verify() either directly
            # (HttpSource subclass) or via a multisrc base class.
            gradle = open(os.path.join(m["_dir"], "build.gradle.kts"), encoding="utf-8").read()
            if ':lib-multisrc:hostlock' not in gradle:
                errors.append(f"{where}: missing hostlock dependency (host lock)")
            own_kt = ""
            for kt in glob.glob(os.path.join(m["_dir"], "src/main/kotlin/**/*.kt"), recursive=True):
                own_kt += open(kt, encoding="utf-8").read()
            if "HostLock.verify()" not in own_kt and ":lib-multisrc:" not in gradle.replace(
                ':lib-multisrc:hostlock', ""
            ):
                errors.append(f"{where}: no HostLock.verify() and no multisrc base (host lock)")
        manifest = os.path.join(m["_dir"], "src/main/AndroidManifest.xml")
        if not os.path.isfile(manifest):
            errors.append(f"{where}: missing AndroidManifest.xml")
        else:
            text = open(manifest, encoding="utf-8").read()
            for needle in ("tachiyomi.extension", "tachiyomi.extension.class", "tachiyomix.extensionLib"):
                if needle not in text:
                    errors.append(f"{manifest}: missing {needle}")
            # Regression 27 Dec 2026: Webtoons pkg was ...id.webtoonstr but
            # the class package was ...id.webtoontr (missing s), so the host
            # resolved ".Webtoons" against the pkg and died ClassNotFound.
            # The manifest class must exist in this module's Kotlin sources.
            cm = re.search(r'tachiyomi\.extension\.class" android:value="([^"]+)"', text)
            if cm:
                cls = cm.group(1)
                fqcn = (str(m.get("pkg", "")) + cls) if cls.startswith(".") else cls
                declared = set()
                for kt in glob.glob(os.path.join(m["_dir"], "src/main/kotlin/**/*.kt"), recursive=True):
                    body = open(kt, encoding="utf-8").read()
                    pm = re.search(r"^package\s+([\w.]+)", body, re.M)
                    for name in re.findall(r"^(?:class|object)\s+(\w+)", body, re.M):
                        declared.add(f"{pm.group(1)}.{name}" if pm else name)
                if fqcn not in declared:
                    errors.append(f"{manifest}: extension class {fqcn} not declared in module (ClassNotFound on device)")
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
