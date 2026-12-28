#!/usr/bin/env python3
"""Validate every extension module. All languages (28 Dec 2026).

28 Dec 2026 (audit EXT-B1-007/009): host-lock and settings checks run
on comment/string-stripped code, so a commented-out HostLock.verify()
or a module missing from settings.gradle.kts can no longer pass by
string-grep. Raw org.json optString is banned outside the shared
hostlock JsonText helper (explicit JSON null -> text "null" bug).
"""
import glob, hashlib, os, re, struct, sys
sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
from tools.common import ALLOWED_LANGS, PKG_RE, ROOT, SLUG_RE, find_extensions, source_id


def strip_kotlin(text):
    """Blank out comments and string/char literals, keeping newlines.

    Kotlin block comments nest; raw strings use triple quotes. String
    templates are treated as string content (a ${...} expression could
    hide code, but nothing we grep for lives inside one legitimately).
    """
    out = []
    i, n = 0, len(text)
    while i < n:
        if text.startswith("//", i):
            j = text.find("\n", i)
            j = n if j < 0 else j
            out.append(" " * (j - i))
            i = j
        elif text.startswith("/*", i):
            depth, j = 1, i + 2
            while j < n and depth:
                if text.startswith("/*", j):
                    depth += 1
                    j += 2
                elif text.startswith("*/", j):
                    depth -= 1
                    j += 2
                else:
                    j += 1
            out.append("".join(c if c == "\n" else " " for c in text[i:j]))
            i = j
        elif text.startswith('"""', i):
            j = text.find('"""', i + 3)
            j = n if j < 0 else j + 3
            out.append("".join(c if c == "\n" else " " for c in text[i:j]))
            i = j
        elif text[i] in "\"'":
            quote, j = text[i], i + 1
            while j < n and text[j] != quote and text[j] != "\n":
                if text[j] == "\\":
                    j += 1
                j += 1
            j = min(j + 1, n)
            out.append(" " * (j - i))
            i = j
        else:
            out.append(text[i])
            i += 1
    return "".join(out)


def _read(path):
    with open(path, encoding="utf-8") as f:
        return f.read()


def _kt_code(directory):
    """Stripped Kotlin of a module, concatenated."""
    code = ""
    for kt in glob.glob(os.path.join(directory, "src/main/kotlin/**/*.kt"), recursive=True):
        code += strip_kotlin(_read(kt)) + "\n"
    return code


def validate(root=None):
    root = root or ROOT
    errors = []
    exts = find_extensions(root)
    if not exts:
        errors.append("no extensions found")

    # Settings coverage (EXT-B1-009): a module not included in
    # settings.gradle.kts silently never builds; an include pointing
    # nowhere breaks the whole build. Check both directions on
    # stripped code so a commented include does not count.
    settings_path = os.path.join(root, "settings.gradle.kts")
    included = set()
    if not os.path.isfile(settings_path):
        errors.append("settings.gradle.kts: missing (settings coverage)")
    else:
        # Keep string literals here (the include paths ARE strings);
        # only comments must not count.
        raw = _read(settings_path)
        no_comments = re.sub(r"/\*.*?\*/", "", raw, flags=re.S)
        no_comments = re.sub(r"//[^\n]*", "", no_comments)
        included = set(re.findall(r'include\(\s*"([^"]+)"\s*\)', no_comments))
        for inc in sorted(included):
            rel = inc.lstrip(":").replace(":", "/")
            if not os.path.isdir(os.path.join(root, rel)):
                errors.append(f"settings.gradle.kts: include {inc} has no directory (settings)")
    for m in exts:
        inc = f":src:{m.get('lang')}:{m.get('slug')}"
        if included and inc not in included:
            errors.append(f"{m['_meta_path']}: {inc} not in settings.gradle.kts (settings)")
    lib_root = os.path.join(root, "lib-multisrc")
    if os.path.isdir(lib_root):
        for lib in sorted(os.listdir(lib_root)):
            if os.path.isdir(os.path.join(lib_root, lib)):
                inc = f":lib-multisrc:{lib}"
                if included and inc not in included:
                    errors.append(f"lib-multisrc/{lib}: {inc} not in settings.gradle.kts (settings)")

    # Which multisrc libs really call HostLock.verify() in code?
    lib_verifies = {}
    if os.path.isdir(lib_root):
        for lib in sorted(os.listdir(lib_root)):
            lib_dir = os.path.join(lib_root, lib)
            if os.path.isdir(lib_dir):
                lib_verifies[lib] = "HostLock.verify()" in _kt_code(lib_dir)

    # Raw optString ban: only the shared helper may call it.
    for kt in (glob.glob(os.path.join(root, "src/**/*.kt"), recursive=True)
               + glob.glob(os.path.join(root, "lib-multisrc/**/*.kt"), recursive=True)):
        if kt.endswith(os.path.join("hostlock", "JsonText.kt")):
            continue
        code = strip_kotlin(_read(kt))
        for match in re.finditer(r"\.optString\s*\(", code):
            line = code.count("\n", 0, match.start()) + 1
            errors.append(f"{kt}:{line}: raw optString banned, use shared optText()")

    seen_pkg, seen_ids, seen_icons = set(), set(), {}
    for m in exts:
        where = m["_meta_path"]
        for field in ("name", "slug", "pkg", "lang", "versionCode", "libVersion", "contentWarning", "sources"):
            if field not in m:
                errors.append(f"{where}: missing {field}")
        if m.get("lang") not in ALLOWED_LANGS:
            errors.append(f"{where}: lang not allowed, got {m.get('lang')!r}")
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
            # Mipmaps either committed, or generated at build time from
            # icon.png by the generateIcon task (all-languages batch
            # 28 Dec 2026: 2298 modules, no 5x duplicate PNGs in git).
            gradle_path = os.path.join(m["_dir"], "build.gradle.kts")
            gradle_text = _read(gradle_path) if os.path.isfile(gradle_path) else ""
            if "generateIcon" not in gradle_text:
                for dpi in ("mdpi", "hdpi", "xhdpi", "xxhdpi", "xxxhdpi"):
                    if not os.path.isfile(os.path.join(m["_dir"], "src/main/res", f"mipmap-{dpi}", "ic_launcher.png")):
                        errors.append(f"{where}: missing mipmap-{dpi}/ic_launcher.png")
        if not os.path.isfile(os.path.join(m["_dir"], "build.gradle.kts")):
            errors.append(f"{where}: missing build.gradle.kts")
        else:
            # Host lock (27 Dec 2026): every extension must bundle the
            # hostlock lib and reach HostLock.verify() either directly
            # (HttpSource subclass) or via a multisrc base class.
            # 28 Dec 2026: judged on stripped code, and the multisrc
            # base must itself verify -- a comment no longer passes.
            gradle_raw = _read(os.path.join(m["_dir"], "build.gradle.kts"))
            gradle = re.sub(r"//[^\n]*", "", re.sub(r"/\*.*?\*/", "", gradle_raw, flags=re.S))
            deps = re.findall(r'(implementation|compileOnly)\(\s*project\(\s*":lib-multisrc:([\w-]+)"\s*\)\s*\)', gradle)
            if ("implementation", "hostlock") not in deps:
                errors.append(f"{where}: missing hostlock implementation dependency (host lock)")
            own_code = _kt_code(m["_dir"])
            via_lib = any(lib_verifies.get(lib) for _cfg, lib in deps if lib != "hostlock")
            if "HostLock.verify()" not in own_code and not via_lib:
                errors.append(f"{where}: no HostLock.verify() in code and no verifying multisrc base (host lock)")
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
                errors.append(f"{where}: source lang not allowed")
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
