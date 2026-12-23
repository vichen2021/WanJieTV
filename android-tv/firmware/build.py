"""独立构建未签名的盒子预装组件。发布签名由装机方在受控环境完成。"""
import argparse
import hashlib
import subprocess
import tempfile
from pathlib import Path
from zipfile import ZipFile, ZIP_DEFLATED


parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--sdk', type=Path, required=True, help='Android SDK 目录')
parser.add_argument('--out', type=Path, required=True, help='未签名 APK 的输出目录')
args = parser.parse_args()
source = Path(__file__).resolve().parent
tools = args.sdk / 'build-tools/36.0.0'
android = args.sdk / 'platforms/android-36/android.jar'
args.out.mkdir(parents=True, exist_ok=True)
apk = args.out / 'BoxIdentity-unsigned.apk'
with tempfile.TemporaryDirectory(dir=args.out) as scratch:
    work = Path(scratch)
    classes = work / 'classes'
    classes.mkdir()
    subprocess.run(['javac', '-proc:none', '-encoding', 'UTF-8', '-source', '8', '-target', '8',
                    '-cp', android, '-d', classes, source / 'BoxIdentityProvider.java'], check=True)
    subprocess.run(['java', '-cp', tools / 'lib/d8.jar', 'com.android.tools.r8.D8', '--release',
                    '--min-api', '23', '--lib', android, '--output', work, *classes.rglob('*.class')], check=True)
    base = work / 'base.apk'
    subprocess.run([tools / 'aapt2', 'link', '-I', android, '--manifest', source / 'AndroidManifest.xml',
                    '-o', base], check=True)
    with ZipFile(base, 'a', compression=ZIP_DEFLATED) as package:
        package.write(work / 'classes.dex', 'classes.dex')
    subprocess.run([tools / 'zipalign', '-f', '4', base, apk], check=True)
    subprocess.run([tools / 'zipalign', '-c', '4', apk], check=True)
    subprocess.run([tools / 'aapt2', 'dump', 'badging', apk], check=True)
print(apk.name, 'SHA256', hashlib.sha256(apk.read_bytes()).hexdigest())
