"""Cross-compile the three iPad binaries on the Mac; products land in `dist/ipad/`.

Nothing compiles on the iPad: the device has no SDK and no `clang`, so a build that only exists
there cannot be reproduced. The `ios/` tree is zipped and pushed to a clean Mac dir, Xcode builds
the app target, clang builds the tweak dylib and the daemon, and the three unsigned products are
pulled back for `scripts/build_deb.py` to package.

Usage:
  python scripts/build_ios.py            # all three products
  python scripts/build_ios.py app       # DsiPad only
  python scripts/build_ios.py tweak      # rdmfi.dylib only
  python scripts/build_ios.py daemon     # dsipadd only

Exit codes: 0 built, 2 the Mac is absent or unreachable, 1 a compile failed.
"""

import argparse
import sys
import tempfile
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "test"))

import machost  # noqa: E402

REMOTE = "dsipad-build"
SRC_REMOTE = "~/%s/ios" % REMOTE
SYM_REMOTE = "~/%s/sym" % REMOTE
PROD_REMOTE = "~/%s/out" % REMOTE
# -target writes straight into SYMROOT, so the product path is fixed without DerivedData.
APP_PRODUCT = "%s/Release-iphoneos/DsiPad.app/DsiPad" % SYM_REMOTE
OUT_DIR = ROOT / "dist" / "ipad"


def pack():
    """One archive instead of a dozen scp calls: the app, the tweak, the daemon and the art."""
    tmp = Path(tempfile.gettempdir()) / "dsipad-build.zip"
    with zipfile.ZipFile(tmp, "w", zipfile.ZIP_DEFLATED) as z:
        for f in sorted((ROOT / "ios").rglob("*")):
            if f.is_file():
                z.write(f, f.relative_to(ROOT / "ios").as_posix())
    return tmp


def stage():
    """Push the ios tree to a clean remote dir. Raises `Absent` on failure."""
    archive = pack()
    rc, out = machost.push(archive, "/tmp/dsipad-build.zip")
    if rc != 0:
        raise machost.Absent("cannot copy the ios tree to the Mac: %s"
                             % machost.clean(out)[-200:])
    script = ("rm -rf ~/%s && mkdir -p ~/%s/ios ~/%s/sym ~/%s/obj ~/%s/out && "
              "cd ~/%s/ios && unzip -q -o /tmp/dsipad-build.zip && rm -f /tmp/dsipad-build.zip"
              % (REMOTE, REMOTE, REMOTE, REMOTE, REMOTE, REMOTE))
    rc, out = machost.ssh(script, timeout=180)
    if rc != 0:
        raise machost.Absent("staging the tree on the Mac failed: %s"
                             % machost.clean(out)[-200:])


def run(script, timeout):
    """Run one compile on the Mac; print the build verdict and report failure."""
    rc, out = machost.ssh(script, timeout=timeout)
    if rc != 0:
        print("Mac build failed:\n%s" % machost.clean(out)[-1500:])
        return False
    verdict = [l for l in out.splitlines() if "** BUILD" in l]
    if verdict:
        print("   %s" % verdict[-1].strip())
    return True


def build_app():
    """-target, not -scheme: the scheme route asks for an eligible iOS destination, which Xcode
    only offers once the downloadable iOS platform is installed. The SDK inside Xcode.app is
    enough to compile and package the app, and $HOME expands to an absolute SYMROOT because
    xcodebuild passes build settings through unexpanded."""
    script = ("xcodebuild -project %s/DsiPad.xcodeproj -target DsiPad "
              "-sdk iphoneos -configuration Release "
              "SYMROOT=$HOME/%s/sym OBJROOT=$HOME/%s/obj "
              "CODE_SIGNING_ALLOWED=NO 2>&1" % (SRC_REMOTE, REMOTE, REMOTE))
    return run(script, 600)


def build_tweak():
    script = ("xcrun --sdk iphoneos clang -fobjc-arc -dynamiclib "
              "-target arm64-apple-ios12.0 -I %s "
              "-framework UIKit -framework Foundation -framework QuartzCore -framework CoreGraphics "
              "-O2 -o %s/rdmfi.dylib %s/rdmfi.m 2>&1"
              % (SRC_REMOTE, PROD_REMOTE, SRC_REMOTE))
    return run(script, 300)


def build_daemon():
    script = ("xcrun --sdk iphoneos clang -O2 -target arm64-apple-ios12.0 "
              "-I %s -framework CoreFoundation -o %s/dsipadd %s/dsipadd/dsipadd.c 2>&1"
              % (SRC_REMOTE, PROD_REMOTE, SRC_REMOTE))
    return run(script, 300)


def pull(remote, name):
    OUT_DIR.mkdir(parents=True, exist_ok=True)
    rc, out = machost.pull(remote, str(OUT_DIR / name))
    if rc != 0:
        print("pull %s failed: %s" % (name, machost.clean(out)[-200:]))
        return False
    size = (OUT_DIR / name).stat().st_size
    print("   %-12s %d bytes -> dist/ipad/" % (name, size))
    return True


PRODUCTS = {
    "app": (build_app, lambda: pull(APP_PRODUCT, "DsiPad")),
    "tweak": (build_tweak, lambda: pull("%s/rdmfi.dylib" % PROD_REMOTE, "rdmfi.dylib")),
    "daemon": (build_daemon, lambda: pull("%s/dsipadd" % PROD_REMOTE, "dsipadd")),
}


def main(argv):
    p = argparse.ArgumentParser(description="Cross-compile the iPad binaries on the Mac.")
    p.add_argument("target", nargs="?", choices=tuple(PRODUCTS) + ("all",), default="all")
    args = p.parse_args(argv)

    if not machost.MAC.get("host"):
        print("`.env` has no MAC_HOST: the iPad binaries need Xcode on the Mac")
        return 2
    try:
        machost.require()
        rc, ver = machost.ssh("xcodebuild -version | head -1", timeout=60)
        if rc != 0 or "Xcode" not in ver:
            raise machost.Absent("no Xcode on the Mac: %s" % machost.clean(ver).strip()[-160:])
    except machost.Absent as e:
        print(str(e))
        return 2

    targets = tuple(PRODUCTS) if args.target == "all" else (args.target,)
    try:
        stage()
    except machost.Absent as e:
        print(str(e))
        return 2

    for name in targets:
        build, fetch = PRODUCTS[name]
        if not build() or not fetch():
            return 1
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
