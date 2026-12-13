"""Run only against a disposable, empty CinemaTv emulator. No release artifact is changed."""
import os
from pathlib import Path
import re
import subprocess as sp
import sys
import time
import xml.etree.ElementTree as ET
import zipfile

TV = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(TV.parent / 'scripts'))
from android_build_common import ENV

SDK = Path(os.environ['ANDROID_HOME'])
BUILD = Path(os.environ['MARCOMOVIE_BUILD_TOOLS'])
EXE = '.exe' if os.name == 'nt' else ''
APP = 'com.pilipala.marcomovie'


def package(port):
    """Only the temporary development APK trusts this run's loopback certificate."""
    key = TV / 'private/development.p12'
    if not key.is_file() or os.getenv('MARCOMOVIE_RELEASE') == '1' or os.getenv('MARCOMOVIE_SIGNING_KEY'):
        raise RuntimeError('Build the TV development APK first, without release signing settings')
    overrides = {'assets/wj_cms_origin.txt': f'https://127.0.0.1:{port}'.encode(),
                 'res/raw/isrg_root_x1.crt': Path('tv.cer').read_bytes()}
    with zipfile.ZipFile(TV / 'build/unsigned.apk') as src, zipfile.ZipFile('test.apk', 'x') as dest:
        for entry in src.infolist():
            data = overrides.pop(entry.filename) if entry.filename in overrides else src.read(entry)
            dest.writestr(entry, data)
    if overrides:
        raise RuntimeError('Missing test resources')
    sp.run([BUILD / ('zipalign' + EXE), '4', 'test.apk', 'aligned.apk'], check=True)
    sp.run(['java', '-jar', BUILD / 'lib/apksigner.jar', 'sign', '--ks', key, '--ks-key-alias', 'marcomovie',
            '--ks-pass', 'env:MARCOMOVIE_KEY_PASSWORD', '--out', 'emulator.apk', 'aligned.apk'],
           env=ENV, check=True)


def verify(port, serial):
    def adb(*args):
        return sp.check_output([SDK / 'platform-tools' / ('adb' + EXE), '-s', serial, *args],
                               encoding='utf8', errors='replace', timeout=20).strip()

    def page():
        name = f'/data/local/tmp/cinema-{port}.xml'
        if 'dumped to' not in adb('shell', 'uiautomator', 'dump', name):
            raise RuntimeError('Unable to read active TV screen')
        try:
            tree = ET.fromstring(adb('shell', 'cat', name))
        finally:
            adb('shell', 'rm', name)
        return ' '.join(n.get('text', '') for n in tree.iter('node') if n.get('package') == APP)

    if not re.fullmatch(r'emulator-[0-9]+', serial) or adb('emu', 'avd', 'name').splitlines()[0] != 'CinemaTv':
        raise RuntimeError('Specify the serial of a disposable CinemaTv AVD')
    if adb('shell', 'pm', 'list', 'packages', APP):
        raise RuntimeError('Refusing to replace an installed app')
    package(port)
    sp.run(['ffmpeg', '-loglevel', 'error', '-nostdin', '-f', 'lavfi', '-i', 'testsrc2=size=640x360:rate=24',
            '-f', 'lavfi', '-i', 'sine=frequency=330', '-t', '45', '-c:v', 'libx264', '-preset', 'ultrafast',
            '-b:v', '650k', '-pix_fmt', 'yuv420p', '-c:a', 'aac', '-movflags', '+faststart', 'tv.mp4'], check=True)
    address = f'tcp:{port}'
    adb('reverse', '--no-rebind', address, address)
    try:
        if 'Success' not in adb('install', '--no-incremental', '-R', 'emulator.apk'):
            raise RuntimeError('Unable to install the temporary APK')
        try:
            adb('shell', 'am', 'start', '-W', '-n', APP + '/.MainActivity')
            time.sleep(5)
            home = page()
            if '我知道了' in home or '重新加载' in home:
                adb('shell', 'input', 'keyevent', '23')
            time.sleep(4)
            adb('shell', 'input', 'keyevent', '19', '22', '23')
            time.sleep(4)
            catalog = page()
            if not all(name in catalog for name in ('Cinema', 'Film', 'Short')):
                raise RuntimeError('CMS catalog did not load')
            adb('shell', 'input', 'keyevent', '20', '20', '22', '23')
            time.sleep(4)
            adb('shell', 'input', 'keyevent', '23')
            time.sleep(6)
            clock = re.search(r'00:(\d\d)/00:45', page())
            if not clock or not 0 < int(clock[1]) < 45:
                raise RuntimeError('Expected the synthetic clip to be playing')
            print('PASS Android TV emulator HTTPS catalog, remote navigation and playback', clock[0])
        finally:
            adb('uninstall', APP)
    finally:
        adb('reverse', '--remove', address)


if __name__ == '__main__':
    verify(int(sys.argv[1]), sys.argv[2])
