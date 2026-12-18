"""Build the customized TV APK; refuse missing CMS and signing configuration."""
import os
from pathlib import Path
import sys
import zipfile


def main():
    origin = os.environ.get("WJ_CMS_ORIGIN", "").strip()
    key = os.environ.get("MARCOMOVIE_SIGNING_KEY", "").strip()
    if not origin:
        raise SystemExit("WJ_CMS_ORIGIN is required for the customized TV build; refusing an unconfigured APK")
    if not key or not Path(key).is_file():
        raise SystemExit("MARCOMOVIE_SIGNING_KEY must point to the existing TV signing key")
    os.environ["WJ_CMS_ORIGIN"] = origin
    import build_android_tv as build
    result = build.main(application_id="com.bj.qmj.xh")
    with zipfile.ZipFile(build.DIST / result["apk"]) as apk:
        if apk.read("assets/wj_cms_origin.txt").decode("utf-8") != origin:
            raise RuntimeError("Packaged CMS origin does not match the requested backend")
    print("PASS customized TV APK contains the requested CMS origin")


if __name__ == "__main__":
    main()
