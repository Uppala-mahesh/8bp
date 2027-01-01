"""Swap only classes2.dex from apktool_rebuilt.apk into a copy of the
original input APK. All other entries are copied byte-for-byte with the
same compression and order. META-INF signature files are excluded."""
import sys, zipfile, hashlib, json

ORIG = r"D:\Downloads\8bp-main\8bp-main\work\app-debug-v2.6.8-free.apk"
REBUILT = r"D:\Downloads\8bp-main\8bp-main\work\apktool_rebuilt.apk"
OUT = r"D:\Downloads\8bp-main\8bp-main\work\unsigned.apk"

SIG_EXCLUDE = {".MF", ".SF", ".RSA", ".DSA", ".EC"}

def is_sig(name):
    if not name.startswith("META-INF/"):
        return False
    base = name.rsplit("/", 1)[-1]
    if base == "MANIFEST.MF":
        return True
    ext = "." + base.rsplit(".", 1)[-1].upper() if "." in base else ""
    return ext in SIG_EXCLUDE

def sha(b):
    return hashlib.sha256(b).hexdigest()

with zipfile.ZipFile(REBUILT) as zr, zipfile.ZipFile(ORIG) as zo:
    new_dex = zr.read("classes2.dex")
    print("classes2.dex from rebuilt: %d bytes sha256=%s" % (len(new_dex), sha(new_dex)))

    orig_names = zo.namelist()
    orig_compr = {i.filename: i.compress_type for i in zo.infolist()}

    with zipfile.ZipFile(OUT, "w", zipfile.ZIP_DEFLATED) as zw:
        for info in zo.infolist():
            name = info.filename
            if is_sig(name):
                continue
            data = zo.read(name)
            if name == "classes2.dex":
                data = new_dex
            # preserve original compression per entry
            ct = orig_compr.get(name, zipfile.ZIP_DEFLATED)
            zi = zipfile.ZipInfo(name, date_time=info.date_time)
            zi.compress_type = ct
            zi.external_attr = info.external_attr
            if ct == zipfile.ZIP_STORED:
                zi.compress_type = zipfile.ZIP_STORED
            zw.writestr(zi, data)

print("wrote", OUT)

# zipdiff: compare original vs swapped (excluding signature entries)
diffs, same = [], 0
with zipfile.ZipFile(ORIG) as za, zipfile.ZipFile(OUT) as zb:
    an = {n for n in za.namelist() if not is_sig(n)}
    bn = set(zb.namelist())
    if an != bn:
        print("ENTRY SET MISMATCH:", "missing:", an - bn, "extra:", bn - an)
        sys.exit(1)
    for n in sorted(an):
        a = za.read(n); b = zb.read(n)
        if sha(a) != sha(b):
            diffs.append((n, len(a), len(b)))
        else:
            same += 1
print("entries identical: %d" % same)
print("entries differing (%d):" % len(diffs))
for n, la, lb in diffs:
    print("  %s  orig=%d  new=%d" % (n, la, lb))
if diffs != [("classes2.dex", *[0]*0)][:1] and len(diffs) != 1:
    pass
only_one = len(diffs) == 1 and diffs[0][0] == "classes2.dex"
print("ASSERT only classes2.dex differs:", only_one)
if not only_one:
    sys.exit(1)