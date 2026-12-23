"""Build the customized TV APK; verify the TV gateway and require the original signing key."""
import os
from pathlib import Path
import zipfile


def main():
    key = os.environ.get("MARCOMOVIE_SIGNING_KEY", "").strip()
    if not key or not Path(key).is_file():
        raise SystemExit("MARCOMOVIE_SIGNING_KEY must point to the existing TV signing key")
    import build_android_tv as build
    origin = (build.MODULE / "cms-assets/wj_cms_origin.txt").read_bytes()
    result = build.main(application_id="com.bj.qmj.xh")
    with zipfile.ZipFile(build.DIST / result["apk"]) as apk:
        if apk.read("assets/wj_cms_origin.txt") != origin:
            raise RuntimeError("Packaged CMS origin does not match the TV gateway")
    print("PASS customized TV APK contains the TV CMS origin")


if __name__ == "__main__":
    main()
