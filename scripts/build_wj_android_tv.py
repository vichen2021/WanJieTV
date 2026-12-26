"""Build the customized TV APK; verify the TV gateway and require the original signing key."""
import os
import argparse
import hashlib
import json
import re
import shutil
import subprocess
import sys
from pathlib import Path
import zipfile


def main():
    """共用 TV 源码与原签名，按需输出 API 23 扫码包和 API 26 直看包。"""
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--variant', choices=('scan', 'direct', 'both'), default='scan')
    parser.add_argument('--ads-sdk', type=Path, help='已核验的 ApexAdx 2.3.0 ZIP')
    parser.add_argument('--ads-out', type=Path, help='广告构建临时目录，必须是不存在的新目录')
    parser.add_argument('--gradle', default='gradle', help='Gradle 8.14 可执行文件')
    args = parser.parse_args()
    if args.variant != 'scan' and (not args.ads_sdk or not args.ads_sdk.is_file() or not args.ads_out):
        parser.error('direct/both 需要 --ads-sdk 与 --ads-out')
    if args.ads_out and args.ads_out.exists():
        parser.error('--ads-out 必须使用新目录，避免复用过期播放器资源')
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
    # 同一基包提供脚本和播放器资源；扫码版继续保持 API 23，不因 SDK 提高门槛。
    scan_apk = build.DIST / (Path(result['apk']).stem + '-android6-scan.apk')
    if args.variant in ('scan', 'both'):
        shutil.copyfile(build.DIST / result['apk'], scan_apk)
        scan_result = dict(result, apk=scan_apk.name, reward_channels=['wechat'])
        scan_apk.with_suffix('.json').write_text(json.dumps(scan_result, indent=2), encoding='utf-8')
        scan_apk.with_suffix('.apk.sha256').write_text(result['sha256'] + '  ' + scan_apk.name + '\n', encoding='ascii')
    if args.variant == 'scan':
        return
    if result['abis'] != ['armeabi-v7a']:
        raise RuntimeError('正式双构建仅支持 armeabi-v7a')
    from android_build_common import run, exe, SDK, JDK, ENV
    subprocess.run([sys.executable, '-B', '-X', 'utf8', str(build.MODULE / 'ads/prepare.py'),
                    str(args.ads_sdk.resolve()), str(args.ads_out.resolve()),
                    '--base-apk', str(build.DIST / result['apk'])], check=True)
    subprocess.run([args.gradle, '-p', str(build.MODULE / 'ads'), '--no-daemon',
                    '--project-cache-dir', str(args.ads_out / 'cache'),
                    '-PadsDir=' + str(args.ads_out.resolve()), '-PproductionTv=true',
                    '--no-problems-report', '--max-workers=4', 'assembleRelease'], env=ENV, check=True)
    unsigned = args.ads_out / 'build/outputs/apk/release/xinghui-tv-ads-release-unsigned.apk'
    aligned = args.ads_out / 'aligned.apk'
    direct_apk = build.DIST / (Path(result['apk']).stem + '-android8-reward.apk')
    run(exe(SDK, 'zipalign'), '-f', '4', unsigned, aligned)
    # 复用原 TV 签名，禁止用 Gradle Debug 签名替换用户安装包。
    run(exe(JDK / 'bin', 'java'), '-jar', SDK / 'lib/apksigner.jar', 'sign', '--ks', key,
        '--ks-key-alias', 'marcomovie', '--ks-pass', 'env:MARCOMOVIE_KEY_PASSWORD', '--out', direct_apk, aligned)
    signature = run(exe(JDK / 'bin', 'java'), '-jar', SDK / 'lib/apksigner.jar',
                    'verify', '--verbose', '--print-certs', direct_apk, capture=True)
    signer = re.search(r'certificate SHA-256 digest:\s*([0-9a-fA-F]{64})', signature)
    if not signer or signer.group(1).lower() != result['signer_sha256']:
        raise RuntimeError('双构建签名不一致')
    run(exe(SDK, 'zipalign'), '-c', '4', direct_apk, capture=True)
    badging = run(exe(SDK, 'aapt'), 'dump', 'badging', direct_apk, capture=True)
    if ("package: name='com.bj.qmj.xh'" not in badging or "sdkVersion:'26'" not in badging
            or f"versionCode='{result['version_code']}'" not in badging or 'application-debuggable' in badging
            or "native-code: 'armeabi-v7a'" not in badging):
        raise RuntimeError('直看包的包名、最低系统、版本、调试标记或 ABI 不匹配')
    with zipfile.ZipFile(direct_apk) as apk:
        if apk.read('assets/wj_cms_origin.txt') != origin:
            raise RuntimeError('直看包网关资源不匹配')
    direct_result = dict(result, apk=direct_apk.name, min_sdk=26, reward_channels=['wechat', 'apexadx'],
                         sha256=hashlib.sha256(direct_apk.read_bytes()).hexdigest(), bytes=direct_apk.stat().st_size)
    direct_apk.with_suffix('.json').write_text(json.dumps(direct_result, indent=2), encoding='utf-8')
    direct_apk.with_suffix('.apk.sha256').write_text(direct_result['sha256'] + '  ' + direct_apk.name + '\n', encoding='ascii')
    print('PASS Android 8 TV reward APK: same package/signature/version, release manifest and gateway verified')


if __name__ == "__main__":
    main()
