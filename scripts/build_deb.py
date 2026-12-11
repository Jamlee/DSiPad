"""Package the three iPad binaries into a jailbreak-installable .deb.

Usage: python scripts/build_deb.py [version]
       without a version, read test/contract.json so the app and the package share one source.
Prerequisites: dsipadd, DsiPad and rdmfi.dylib are in dist/ipad/ (built by scripts/build_ios.py).

Output: dist/v<version>/dsipad_<version>_iphoneos-arm.deb, the folder scripts/install.py reads.
Install: dpkg -i dsipad_<version>_iphoneos-arm.deb (as root over SSH on the jailbroken iPad)
"""
import glob
import gzip
import io
import json
import os
import sys
import tarfile
import time

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
DEB_DIR = os.path.join(ROOT, "scripts", "DEBIAN")
BIN_DIR = os.path.join(ROOT, "dist", "ipad")

CONTRACT = os.path.join(ROOT, "test", "contract.json")
with open(CONTRACT, encoding="utf-8") as f:
    VERSION = json.load(f)["version"]["name"]
if len(sys.argv) > 1:
    VERSION = sys.argv[1]
PKG = "com.jamlee.dsipad"
ARCH = "iphoneos-arm"

# (源文件, 包内路径, 权限)
FILES = [
    (os.path.join(BIN_DIR, "dsipadd"), "./chimera/demo/dsipadd", 0o755),
    (os.path.join(ROOT, "ios/dsipadd/com.jamlee.dsipadd.plist"),
     "./Library/LaunchDaemons/com.jamlee.dsipadd.plist", 0o644),
    (os.path.join(BIN_DIR, "rdmfi.dylib"), "./usr/lib/TweakInject/rdmfi.dylib", 0o644),
    (os.path.join(ROOT, "ios/rdmfi.plist"), "./usr/lib/TweakInject/rdmfi.plist", 0o644),
    (os.path.join(BIN_DIR, "DsiPad"), "./Applications/DsiPad.app/DsiPad", 0o755),
    (os.path.join(ROOT, "ios/DsiPad/Info.plist"), "./Applications/DsiPad.app/Info.plist", 0o644),
    (os.path.join(ROOT, "ios/DsiPad/Icon.png"), "./Applications/DsiPad.app/Icon.png", 0o644),
    (os.path.join(ROOT, "ios/DsiPad/Icon@2x.png"), "./Applications/DsiPad.app/Icon@2x.png", 0o644),
    (os.path.join(ROOT, "ios/DsiPad/Icon@3x.png"), "./Applications/DsiPad.app/Icon@3x.png", 0o644),
] + [
    # Every theme's background, not just the default one: the package carries assets/*.jpg beside
    # the binary, and a package that ships the binary alone leaves whatever art the last install wrote.
    (p, "./Applications/DsiPad.app/" + os.path.basename(p), 0o644)
    for p in sorted(glob.glob(os.path.join(ROOT, "ios/DsiPad/assets", "*.jpg")))
]

SCRIPTS = ["control", "postinst", "prerm"]


def check_inputs():
    missing = [src for src, _, _ in FILES if not os.path.isfile(src)]
    if missing:
        sys.exit("缺少文件：\n  " + "\n  ".join(missing))


def make_tar(entries, gz_name_hint):
    """entries: [(name, data bytes, mode)] -> gzip 压缩的 tar 字节"""
    raw = io.BytesIO()
    with tarfile.open(fileobj=raw, mode="w", format=tarfile.GNU_FORMAT) as tar:
        for name, data, mode in entries:
            info = tarfile.TarInfo(name)
            info.size = len(data)
            info.mode = mode
            info.uid = info.gid = 0
            info.uname = info.gname = "root"
            info.mtime = int(time.time())
            tar.addfile(info, io.BytesIO(data))
    out = io.BytesIO()
    with gzip.GzipFile(fileobj=out, mode="wb", compresslevel=9, mtime=0) as gz:
        gz.write(raw.getvalue())
    return out.getvalue()


def ar_member(name, data):
    header = (
        f"{name:<16}"
        f"{int(time.time()):<12}"
        f"{0:<6}{0:<6}"
        f"{0o100644:<8o}"
        f"{len(data):<10}"
        "`\n"
    ).encode("ascii")
    if len(data) % 2:
        data += b"\n"
    return header + data


def main():
    check_inputs()

    total = 0
    data_entries = []
    for src, dest, mode in FILES:
        with open(src, "rb") as f:
            blob = f.read()
        total += len(blob)
        data_entries.append((dest, blob, mode))

    control_tpl = open(os.path.join(DEB_DIR, "control"), encoding="utf-8").read()
    control = control_tpl.replace("{{VERSION}}", VERSION).replace(
        "{{SIZE}}", str(max(1, total // 1024)))
    control_entries = [("./control", control.encode("utf-8"), 0o644)]
    for s in SCRIPTS[1:]:
        with open(os.path.join(DEB_DIR, s), "rb") as f:
            control_entries.append((f"./{s}", f.read(), 0o755))

    control_tar = make_tar(control_entries, "control")
    data_tar = make_tar(data_entries, "data")

    deb = b"!<arch>\n"
    deb += ar_member("debian-binary", b"2.0\n")
    deb += ar_member("control.tar.gz", control_tar)
    deb += ar_member("data.tar.gz", data_tar)

    name = f"dsipad_{VERSION}_{ARCH}.deb"
    # The archive folder, not dist/: scripts/install.py reads dist/v<version>/ and silently
    # installed the previous build when the package landed a level up.
    out_dir = os.path.join(ROOT, "dist", "v" + VERSION)
    path = os.path.join(out_dir, name)
    os.makedirs(out_dir, exist_ok=True)
    with open(path, "wb") as f:
        f.write(deb)
    print(f"{os.path.relpath(path, ROOT)}  {len(deb)/1024:.1f} KB  "
          f"({len(FILES)} 个文件, Installed-Size {total//1024} KB)")


if __name__ == "__main__":
    main()
