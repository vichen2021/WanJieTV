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
    """在指定空白模拟器上验收账号、选片、播放进度和单集自然结束"""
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

    def sign_out(nodes):
        if not any(n.get('text') == '退出当前账号' and n.get('focused') == 'true' for n in nodes):
            tap(nodes, '退出当前账号')
        adb('shell', 'input', 'keyevent', '23')
        time.sleep(1)

    def check_nav_focus(nodes, label):
        if not any(n.get('content-desc') == label and n.get('focused') == 'true'
                   and n.get('selected') == 'true' for n in nodes):
            raise RuntimeError('Expected the active TV tab to retain focus: ' + label)

    def account():
        adb('shell', 'input', 'keyevent', '19', '21')
        time.sleep(3)
        mine = screen()
        check_nav_focus(mine, '我的')
        labels = {n.get('text', '') for n in mine}
        if not {'我的收藏', '观看历史'}.issubset(labels) or labels.intersection({
                '本机收藏', '本机历史', '资料与在线记录', '管理网盘登录', '服务导航', '最新消息',
                '外观与播放', '问题与建议', '自有片库收藏与观看记录随账号同步', '登录后，即可同步收藏和观看记录。'}):
            raise RuntimeError('Unexpected Mine cards or captions')
        tap(mine, '进入账号资料')
        time.sleep(1)
        auto = screen()
        if not any(re.fullmatch(r'tv[a-z0-9]{10}', n.get('text', '')) for n in auto):
            raise RuntimeError('Expected an automatically registered TV account')
        sign_out(auto)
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
                sign_out(signed)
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
            adb('shell', 'input', 'keyevent', '19', '22')
            time.sleep(4)
            nodes = screen()
            check_nav_focus(nodes, '片库')
            catalog = ' '.join(n.get('text', '') for n in nodes)
            if not all(name in catalog for name in ('Cinema', 'Film', 'Short')):
                raise RuntimeError('CMS catalog did not load')
            adb('shell', 'input', 'keyevent', '20', '20', '20', '22', '23')
            time.sleep(4)
            adb('shell', 'input', 'keyevent', '23')
            # The on-screen display hides after five seconds. Show it with UP
            # (never seek or toggle pause) and require a moving playback clock.
            started = time.monotonic()
            deadline = started + 25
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
            # 单集样片无下一集，等播放器自然结束后检查终态，不按确认键或拖动时间轴。
            deadline = started + 73
            time.sleep(max(0, started + 39 - time.monotonic()))
            last_clock = clock[0]
            while time.monotonic() < deadline:
                state = page()
                stamp = re.search(r'00:(\d\d)\s*/\s*00:45', state)
                if stamp:
                    last_clock = stamp[0]
                if '播放结束' in state and time.monotonic() - started >= 43:
                    print('PASS Android TV emulator natural end of single 45-second episode', last_clock)
                    break
                if not stamp:
                    adb('shell', 'input', 'keyevent', '19')
                time.sleep(.8)
            else:
                raise RuntimeError('Expected natural completion of the TV clip, last clock ' + last_clock)
        finally:
            adb('uninstall', APP)
    finally:
        adb('reverse', '--remove', address)


if __name__ == '__main__':
    verify(int(sys.argv[1]), sys.argv[2])
