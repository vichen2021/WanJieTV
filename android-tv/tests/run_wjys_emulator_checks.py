"""Run only against a disposable, empty CinemaTv emulator. No release artifact is changed."""
import os
from pathlib import Path
import re
import secrets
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

    def screen():
        name = f'/data/local/tmp/cinema-{port}.xml'
        for _ in range(2):
            if 'dumped to' in adb('shell', 'uiautomator', 'dump', name):
                break
        else:
            raise RuntimeError('Unable to read active TV screen')
        try:
            tree = ET.fromstring(adb('shell', 'cat', name))
        finally:
            adb('shell', 'rm', name)
        return [n for n in tree.iter('node') if n.get('package') == APP]

    def page():
        return ' '.join(n.get('text', '') for n in screen())

    def tap(nodes, label):
        for node in nodes:
            if any(node.get(key, '').startswith(label) for key in ('text', 'content-desc')):
                x1, y1, x2, y2 = map(int, re.findall(r'\d+', node.get('bounds', '')))
                adb('shell', 'input', 'tap', str((x1 + x2) // 2), str((y1 + y2) // 2))
                return
        raise RuntimeError('TV control unavailable: ' + label)

    def account():
        adb('shell', 'input', 'keyevent', '19', '21', '23')
        time.sleep(3)
        tap(screen(), '进入账号资料')
        time.sleep(1)
        user = 'test' + secrets.token_hex(3)
        password = secrets.token_hex(10)
        for action in ('注册并登录', '登录'):
            nodes = screen()
            fields = [n for n in nodes if n.get('class') == 'android.widget.EditText']
            if len(fields) != 2 or fields[1].get('password') != 'true':
                raise RuntimeError('Expected account name and masked password inputs')
            for node, value in zip(fields, (user, password)):
                x1, y1, x2, y2 = map(int, re.findall(r'\d+', node.get('bounds', '')))
                adb('shell', 'input', 'tap', str((x1 + x2) // 2), str((y1 + y2) // 2))
                time.sleep(.4)
                # Only alphanumeric random values. Keep the password out of host command lines.
                sp.run([SDK / 'platform-tools' / ('adb' + EXE), '-s', serial, 'shell'],
                       input=('input text ' + value + '\n').encode('ascii'),
                       stdout=sp.DEVNULL, stderr=sp.DEVNULL, check=True, timeout=10)
                if 'mInputShown=true' in adb('shell', 'dumpsys', 'input_method'):
                    adb('shell', 'input', 'keyevent', '4')
                time.sleep(.5)
            # TV buttons take focus on the first touch. Activate with the remote.
            adb('shell', 'input', 'keyevent', '20')
            if action == '注册并登录':
                adb('shell', 'input', 'keyevent', '20')
            ready = screen()
            if not any(n.get('text') == action and n.get('focused') == 'true' for n in ready):
                raise RuntimeError('Unable to focus ' + action)
            adb('shell', 'input', 'keyevent', '23')
            time.sleep(2)
            signed = screen()
            if not (any(n.get('text') == user and n.get('class') != 'android.widget.EditText' for n in signed) and
                    any(n.get('text') == '退出当前账号' for n in signed)):
                raise RuntimeError('Expected the registered profile after ' + action)
            if action == '注册并登录':
                if not any(n.get('text') == '退出当前账号' and n.get('focused') == 'true' for n in signed):
                    tap(signed, '退出当前账号')
                adb('shell', 'input', 'keyevent', '23')
                time.sleep(1)
        print('PASS Android TV emulator account UI, masked password, registration, logout and sign-in')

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
            account()
            adb('shell', 'am', 'force-stop', APP)
            adb('shell', 'am', 'start', '-W', '-n', APP + '/.MainActivity')
            time.sleep(5)
            adb('shell', 'input', 'keyevent', '19', '22', '23')
            time.sleep(4)
            catalog = page()
            if not all(name in catalog for name in ('Cinema', 'Film', 'Short')):
                raise RuntimeError('CMS catalog did not load')
            adb('shell', 'input', 'keyevent', '20', '20', '22', '23')
            time.sleep(4)
            adb('shell', 'input', 'keyevent', '23')
            # The on-screen display hides after five seconds. Show it with UP
            # (never seek or toggle pause) and require a moving playback clock.
            deadline = time.monotonic() + 25
            previous = None
            time.sleep(2)
            while time.monotonic() < deadline:
                clock = re.search(r'00:(\d\d)\s*/\s*00:45', page())
                if clock and 0 < int(clock[1]) < 45:
                    if previous and int(clock[1]) > int(previous[1]):
                        print('PASS Android TV emulator HTTPS catalog, remote navigation and playback',
                              previous[0], '->', clock[0])
                        break
                    previous = clock
                else:
                    adb('shell', 'input', 'keyevent', '19')
                time.sleep(1)
            else:
                raise RuntimeError('Expected two increasing playback timestamps for the synthetic clip')
        finally:
            adb('uninstall', APP)
    finally:
        adb('reverse', '--remove', address)


if __name__ == '__main__':
    verify(int(sys.argv[1]), sys.argv[2])
