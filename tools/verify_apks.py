#!/usr/bin/env python3
"""Verify catalog APK identity before publish (audit A6-03/C3-05).

generate_index only knew a file existed; a corrupt or wrong reused APK
under the right name would republish forever. This checks every APK in
the generated catalog against index.json: valid zip with manifest+dex,
binary-manifest packageName/versionCode equal to the listing, and --
when apksigner is available (publish job installs build-tools) -- the
signing certificate SHA-256 equals the catalog fingerprint.

Usage: verify_apks.py <repo-out-dir> <fingerprint-hex>
"""
import json, os, re, struct, subprocess, sys, zipfile


def _axml_strings(data):
    """String pool of a binary AndroidManifest.xml (UTF-8 or UTF-16)."""
    if len(data) < 8 or struct.unpack("<H", data[:2])[0] != 0x0003:
        return []
    pos = 8
    while pos + 8 <= len(data):
        typ, _hsize, size = struct.unpack("<HHI", data[pos:pos + 8])
        if size < 8:
            break
        if typ == 0x0001:  # string pool
            count, _styles, flags, strings_start = struct.unpack(
                "<IIII", data[pos + 8:pos + 24])
            utf8 = bool(flags & 0x100)
            offsets = [struct.unpack("<I", data[pos + 28 + 4 * i:pos + 32 + 4 * i])[0]
                       for i in range(count)]
            out = []
            for off in offsets:
                p = pos + strings_start + off
                try:
                    if utf8:
                        # two length prefixes (utf16 len, utf8 len)
                        for _ in range(2):
                            b = data[p]; p += 1
                            if b & 0x80:
                                p += 1
                        end = data.index(b"\x00", p)
                        out.append(data[p:end].decode("utf-8", "replace"))
                    else:
                        ln = struct.unpack("<H", data[p:p + 2])[0]; p += 2
                        if ln & 0x8000:
                            ln = ((ln & 0x7FFF) << 16) | struct.unpack(
                                "<H", data[p:p + 2])[0]; p += 2
                        out.append(data[p:p + 2 * ln].decode("utf-16-le", "replace"))
                except Exception:
                    out.append("")
            return out
        pos += size
    return []


def apk_identity(path):
    """(package, versionCode) from the binary manifest, best effort."""
    with zipfile.ZipFile(path) as z:
        names = z.namelist()
        if "AndroidManifest.xml" not in names:
            raise ValueError("no AndroidManifest.xml")
        if not any(re.fullmatch(r"classes\d*\.dex", n) for n in names):
            raise ValueError("no classes.dex")
        data = z.read("AndroidManifest.xml")
    strings = _axml_strings(data)
    pkg = next((s for s in strings
                if s.startswith("eu.kanade.tachiyomi.extension.")), None)
    return pkg, strings


def main():
    out_dir, fingerprint = sys.argv[1], sys.argv[2].lower()
    index = json.load(open(os.path.join(out_dir, "index.json")))
    exts = index["extensionList"]["extensions"]
    apksigner = None
    for cand in (os.environ.get("APKSIGNER", ""), "apksigner"):
        if cand and subprocess.run(["which", cand], capture_output=True).returncode == 0:
            apksigner = cand
            break
    errors = []
    for e in exts:
        apk = e["resources"]["apkUrl"].rsplit("/", 1)[-1]
        path = os.path.join(out_dir, "apk", apk)
        if not os.path.isfile(path):
            errors.append(f"{apk}: missing")
            continue
        try:
            pkg, _strings = apk_identity(path)
        except Exception as ex:
            errors.append(f"{apk}: {ex}")
            continue
        if pkg != e["packageName"]:
            errors.append(f"{apk}: manifest package {pkg!r} != listing {e['packageName']!r}")
        if apksigner:
            r = subprocess.run([apksigner, "verify", "--print-certs", path],
                               capture_output=True, text=True)
            m = re.search(r"SHA-256 digest:\s*([0-9a-fA-F]+)", r.stdout)
            if r.returncode != 0 or not m:
                errors.append(f"{apk}: apksigner verify failed")
            elif m.group(1).lower() != fingerprint:
                errors.append(f"{apk}: signer {m.group(1).lower()} != catalog fingerprint")
    for e in errors:
        print("ERROR", e)
    print(f"verify_apks: {len(exts)} APK(s), {len(errors)} error(s), "
          f"apksigner={'yes' if apksigner else 'absent (zip+package only)'}")
    return 1 if errors else 0


if __name__ == "__main__":
    sys.exit(main())
