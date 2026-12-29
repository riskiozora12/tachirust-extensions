#!/usr/bin/env python3
"""Validate every extension module. All languages (28 Dec 2026).

28 Dec 2026 (audit EXT-B1-007/009): host-lock and settings checks run
on comment/string-stripped code, so a commented-out HostLock.verify()
or a module missing from settings.gradle.kts can no longer pass by
string-grep. Raw org.json optString is banned outside the shared
hostlock JsonText helper (explicit JSON null -> text "null" bug).
"""
import glob, hashlib, json, os, re, struct, sys
import xml.etree.ElementTree as ET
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


CW_VALUE = {"SAFE": "0", "MIXED": "1", "NSFW": "2"}
ALLOWED_DEPS = {
    "com.github.keiyoushi:extensions-lib:42255ee5fa",
    "com.squareup.okhttp3:okhttp:5.5.1",
    "org.jspecify:jspecify:1.0.0",
    "org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0",
    "org.jsoup:jsoup:1.24.1",
    "androidx.preference:preference-ktx:1.2.1",
    "com.github.mihonapp:injekt:91edab2317",
}
ANDROID_NS = "{http://schemas.android.com/apk/res/android}"


def _manifest_meta(text):
    """meta-data name->value + component tags, parsed as XML so attribute
    order and XML comments cannot fool the check (audit A6-10)."""
    try:
        root_el = ET.fromstring(text)
    except ET.ParseError:
        return None, set()
    meta, tags = {}, set()
    for el in root_el.iter():
        tags.add(el.tag.rsplit("}", 1)[-1])
        if el.tag.rsplit("}", 1)[-1] == "meta-data":
            name = el.get(ANDROID_NS + "name")
            if name:
                meta[name] = el.get(ANDROID_NS + "value")
    return meta, tags


def validate(root=None):
    root = root or ROOT
    errors = []
    # Audit A6-01/A6-12: a module dir without extension.json used to be
    # invisible (silently dropped from the catalog), and a malformed
    # meta crashed the validator hiding every other error.
    src_root = os.path.join(root, "src")
    meta_bad = False
    if os.path.isdir(src_root):
        for lang in sorted(os.listdir(src_root)):
            lang_dir = os.path.join(src_root, lang)
            if not os.path.isdir(lang_dir):
                continue
            for slug in sorted(os.listdir(lang_dir)):
                mod_dir = os.path.join(lang_dir, slug)
                if not os.path.isdir(mod_dir):
                    continue
                meta_path = os.path.join(mod_dir, "extension.json")
                if not os.path.isfile(meta_path):
                    errors.append(f"{mod_dir}: module dir without extension.json (invisible module)")
                    meta_bad = True
                    continue
                try:
                    with open(meta_path, encoding="utf-8") as f:
                        parsed = json.load(f)
                    if not isinstance(parsed, dict):
                        raise ValueError("extension.json is not an object")
                except Exception as e:
                    errors.append(f"{meta_path}: malformed extension.json: {e}")
                    meta_bad = True
    if meta_bad:
        return errors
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
        included = set()
        for args in re.findall(r'include\(([^)]*)\)', no_comments):
            included |= set(re.findall(r'"([^"]+)"', args))
        if not included:
            errors.append("settings.gradle.kts: no include() parsed (settings coverage fail-open)")
        for inc in sorted(included):
            rel = inc.lstrip(":").replace(":", "/")
            if not os.path.isdir(os.path.join(root, rel)):
                errors.append(f"settings.gradle.kts: include {inc} has no directory (settings)")
    for m in exts:
        inc = f":src:{m.get('lang')}:{m.get('slug')}"
        if inc not in included:
            errors.append(f"{m['_meta_path']}: {inc} not in settings.gradle.kts (settings)")
    lib_root = os.path.join(root, "lib-multisrc")
    if os.path.isdir(lib_root):
        for lib in sorted(os.listdir(lib_root)):
            if os.path.isdir(os.path.join(lib_root, lib)):
                inc = f":lib-multisrc:{lib}"
                if inc not in included:
                    errors.append(f"lib-multisrc/{lib}: {inc} not in settings.gradle.kts (settings)")

    # Which multisrc libs really call HostLock.verify() in code, and which
    # classes do they declare? (Audit C3-14: depending on a verifying lib
    # is not enough; the module class must extend one of its classes, and
    # a direct verify() must sit in an init block, not a dead function.)
    lib_verifies, lib_classes = {}, {}
    if os.path.isdir(lib_root):
        for lib in sorted(os.listdir(lib_root)):
            lib_dir = os.path.join(lib_root, lib)
            if os.path.isdir(lib_dir):
                code = _kt_code(lib_dir)
                lib_verifies[lib] = bool(re.search(
                    r"init\s*\{[^}]*HostLock\.verify\(\)", code, re.S))
                lib_classes[lib] = set(re.findall(
                    r"^(?:open\s+|abstract\s+)?class\s+(\w+)", code, re.M))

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
        if (not isinstance(m.get("versionCode"), int)
                or isinstance(m.get("versionCode"), bool)
                or m["versionCode"] < 1):
            errors.append(f"{where}: versionCode must be an int >= 1")
        if str(m.get("name", "")) != str(m.get("name", "")).strip():
            errors.append(f"{where}: name has leading/trailing space (source id mismatch)")
        # Audit C3-03: meta lang/slug must match the directory they live in.
        dir_lang = os.path.basename(os.path.dirname(m["_dir"]))
        dir_slug = os.path.basename(m["_dir"])
        if m.get("lang") != dir_lang or m.get("slug") != dir_slug:
            errors.append(f"{where}: meta lang/slug {m.get('lang')}/{m.get('slug')} != dir {dir_lang}/{dir_slug}")
        if str(m.get("libVersion")) != "1.6":
            errors.append(f"{where}: libVersion must be 1.6")
        if m.get("contentWarning") not in ("SAFE", "MIXED", "NSFW"):
            errors.append(f"{where}: bad contentWarning")
        # Wajib icon semua sumber: one source per extension APK, because the
        # host shows the extension icon for every source inside it. Bundling
        # several sites in one APK makes them share one generic icon.
        if not isinstance(m.get("sources"), list) or len(m.get("sources") or []) != 1:
            errors.append(f"{where}: exactly 1 source per extension required (own site-logo icon)")
        icon_path = os.path.join(m["_dir"], "icon.png")
        if not os.path.isfile(icon_path):
            errors.append(f"{where}: missing icon.png")
        else:
            data = open(icon_path, "rb").read()
            if len(data) < 24 or data[:8] != b"\x89PNG\r\n\x1a\n" or struct.unpack(">II", data[16:24]) != (256, 256):
                errors.append(f"{where}: icon.png must be 256x256 PNG")
            digest = hashlib.md5(data).hexdigest()
            src0 = (m.get("sources") or [{}])[0]
            src_name = src0.get("name") if isinstance(src0, dict) else None
            if digest in seen_icons and seen_icons[digest] != src_name:
                errors.append(f"{where}: icon.png duplicates {seen_icons[digest]} (each source needs its own site logo)")
            seen_icons[digest] = src_name
            # Mipmaps either committed, or generated at build time from
            # icon.png by the generateIcon task (all-languages batch
            # 28 Dec 2026: 2298 modules, no 5x duplicate PNGs in git).
            gradle_path = os.path.join(m["_dir"], "build.gradle.kts")
            gradle_text = _read(gradle_path) if os.path.isfile(gradle_path) else ""
            gradle_nocomment = re.sub(r"//[^\n]*", "", re.sub(r"/\*.*?\*/", "", gradle_text, flags=re.S))
            if "generateIcon" not in gradle_nocomment:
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
            own_init_verify = bool(re.search(
                r"init\s*\{[^}]*HostLock\.verify\(\)", own_code, re.S))
            via_lib = False
            for _cfg, lib in deps:
                if lib == "hostlock" or not lib_verifies.get(lib):
                    continue
                # Module must actually extend a class from that lib:
                # imported multisrc.<lib>.<Class> used as a supertype.
                for cls in lib_classes.get(lib, set()):
                    if re.search(r":\s*" + re.escape(cls) + r"\s*[(<]", own_code):
                        via_lib = True
            if not own_init_verify and not via_lib:
                errors.append(f"{where}: no HostLock.verify() in init and no verifying multisrc base class extended (host lock)")
            # Audit A6-13: template drift (extra deps, applicationId or
            # versionCode detached from meta, minify off) must not pass.
            for dep in re.findall(r'(?:implementation|compileOnly)\("([^"]+)"\)', gradle):
                if dep not in ALLOWED_DEPS:
                    errors.append(f"{where}: dependency not in template allowlist: {dep}")
            if re.search(r"applicationId\s*=\s*\"", gradle):
                errors.append(f"{where}: applicationId hardcoded, must come from extension.json")
            if re.search(r"versionCode\s*=\s*\d", gradle):
                errors.append(f"{where}: versionCode hardcoded, must come from extension.json")
            if re.search(r"isMinifyEnabled\s*=\s*false", gradle):
                errors.append(f"{where}: isMinifyEnabled=false breaks suspend signatures")
        manifest = os.path.join(m["_dir"], "src/main/AndroidManifest.xml")
        if not os.path.isfile(manifest):
            errors.append(f"{where}: missing AndroidManifest.xml")
        else:
            text = open(manifest, encoding="utf-8").read()
            meta_data, tags = _manifest_meta(text)
            if meta_data is None:
                errors.append(f"{manifest}: not well-formed XML")
                meta_data = {}
            if "uses-feature" not in tags:
                errors.append(f"{manifest}: missing uses-feature tachiyomi.extension")
            for needle in ("tachiyomi.extension.class", "tachiyomix.extensionLib",
                           "tachiyomix.contentWarning"):
                if needle not in meta_data:
                    errors.append(f"{manifest}: missing {needle}")
            # Audit C3-03/F-03: manifest must agree with extension.json
            # (Bacami shipped MIXED in meta, SAFE=0 in manifest).
            if meta_data.get("tachiyomix.contentWarning") is not None and \
                    meta_data["tachiyomix.contentWarning"] != CW_VALUE.get(m.get("contentWarning")):
                errors.append(f"{manifest}: contentWarning {meta_data['tachiyomix.contentWarning']} != meta {m.get('contentWarning')}")
            if meta_data.get("tachiyomix.extensionLib") is not None and \
                    meta_data["tachiyomix.extensionLib"] != str(m.get("libVersion")):
                errors.append(f"{manifest}: extensionLib {meta_data['tachiyomix.extensionLib']} != meta {m.get('libVersion')}")
            for bad_tag in ("uses-permission", "activity", "service", "receiver", "provider"):
                if bad_tag in tags:
                    errors.append(f"{manifest}: {bad_tag} not allowed in extension template")
            # Regression 27 Dec 2026: Webtoons pkg was ...id.webtoonstr but
            # the class package was ...id.webtoontr (missing s), so the host
            # resolved ".Webtoons" against the pkg and died ClassNotFound.
            # The manifest class must exist in this module's Kotlin sources.
            cls = meta_data.get("tachiyomi.extension.class")
            if cls:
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
            if not isinstance(s, dict) or not s.get("name") or not s.get("lang"):
                errors.append(f"{where}: source missing name/lang")
                continue
            if s.get("lang") not in ALLOWED_LANGS:
                errors.append(f"{where}: source lang not allowed")
            if s.get("lang") != m.get("lang"):
                errors.append(f"{where}: source lang {s.get('lang')} != meta lang {m.get('lang')}")
            if not str(s.get("baseUrl", "")).startswith("https://"):
                errors.append(f"{where}: source baseUrl must be https")
            if str(s["name"]) != str(s["name"]).strip():
                errors.append(f"{where}: source name has leading/trailing space")
            sid = source_id(s["name"], s["lang"], s.get("versionId", 1))
            if sid in seen_ids:
                errors.append(f"{where}: duplicate source id {sid}")
            seen_ids.add(sid)
        # Audit A6-04: GenericEnSource("Name", "https://...", lang) in the
        # module must match meta sources[0], or catalog source_id/homeUrl
        # silently diverge from the runtime source.
        raw_code = ""
        for kt in glob.glob(os.path.join(m["_dir"], "src/main/kotlin/**/*.kt"), recursive=True):
            raw_code += _read(kt) + "\n"
        gm = re.search(r'GenericEnSource\(\s*"([^"]+)"\s*,\s*"([^"]+)"', raw_code)
        src0 = (m.get("sources") or [{}])[0]
        if gm and isinstance(src0, dict):
            if gm.group(1) != src0.get("name"):
                errors.append(f"{where}: GenericEnSource name {gm.group(1)!r} != meta source name {src0.get('name')!r}")
            if gm.group(2).rstrip("/") != str(src0.get("baseUrl", "")).rstrip("/"):
                errors.append(f"{where}: GenericEnSource baseUrl {gm.group(2)!r} != meta {src0.get('baseUrl')!r}")
    return errors

if __name__ == "__main__":
    errs = validate()
    for e in errs:
        print("ERROR", e)
    print(f"{'FAILED' if errs else 'OK'}: {len(find_extensions())} extension(s), {len(errs)} error(s)")
    sys.exit(1 if errs else 0)
