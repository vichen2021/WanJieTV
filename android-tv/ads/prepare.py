"""在独立输出目录准备 Android TV 广告调试构建，不向正式工程写入 SDK。"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import sys
import xml.etree.ElementTree as ET
import zipfile

TV = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(TV))
from tv_java_sources import java_sources
sys.path.insert(0, str(TV.parent / 'scripts'))
from android_build_common import cms_config_assets

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('sdk', type=Path)
parser.add_argument('out', type=Path)
parser.add_argument('--cms-origin', default='', help='广告联调专用 CMS HTTPS 网关，未配置时不请求广告')
args = parser.parse_args()
out = args.out
# 原生包和 Flutter 插件内的 Android 依赖相同，按已核验的压缩包选择目录。
digest = hashlib.sha256(args.sdk.read_bytes()).hexdigest()
if digest == '954f82b531a301240653e65f54fe9b245c88705edae1c0d570f556eeeeaa0029':
    root = 'ApexAdx_2.3.0/'
    libs = root + 'libs/'
elif digest == 'b6e6d543e306b2ab4b269558b99017fe5c52ac9e8d44b1e3b2b4ead2af4c2d3f':
    root = 'flutter_sdk_2.3.0/'
    libs = root + 'apex_adx_plugin/android/libs/'
else:
    parser.error('请使用已核验的 ApexAdx_2.3.0.zip 或 flutter_sdk_2.3.0.zip，升级时重新核对依赖和接口')
(out / 'libs').mkdir(parents=True)
(out / 'res/xml').mkdir(parents=True)
# 只使用本次显式指定的测试网关，忽略环境中的正式构建配置。
if args.cms_origin:
    os.environ['WJ_CMS_ORIGIN'] = args.cms_origin
    origin = cms_config_assets(out) / 'wj_cms_origin.txt'
    (out / 'assets').mkdir(exist_ok=True)
    origin.replace(out / 'assets' / origin.name)

# 只提取 Android 依赖和 Provider 配置，保留电视端原有网络策略。
with zipfile.ZipFile(args.sdk) as sdk:
    for name in sdk.namelist():
        if name.startswith(libs) and name.endswith('.aar'):
            (out / 'libs' / Path(name).name).write_bytes(sdk.read(name))
    for xml in ('file_paths.xml', 'gdt_file_path.xml'):
        (out / 'res/xml' / xml).write_bytes(sdk.read(root + 'xml/' + xml))

# 复用原有 TV 的源码筛选以及已构建的播放器与脚本运行时，不沿用原包 CMS 地址。
for source in java_sources(TV.parent):
    if source.is_relative_to(TV.parent / 'shared'):
        target = out / 'shared' / Path(*source.relative_to(TV.parent / 'shared').parts[1:])
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(source, target)
with zipfile.ZipFile(TV / 'build/unsigned.apk') as apk:
    for name in apk.namelist():
        if name.startswith(('assets/', 'lib/armeabi-v7a/')) and name != 'assets/wj_cms_origin.txt':
            apk.extract(name, out)

# 其余通用依赖交给 Gradle 统一解析，避免 SDK 和客户端重复打入 AndroidX。
for manifest in TV.glob('*dependencies.json'):
    for dep in json.loads(manifest.read_text(encoding='utf-8')):
        if dep['name'] not in ('jsoup', 'wrapper-android', 'wrapper-java', 'ZXing core', 'libmpv', 'jlibtorrent') and not dep['name'].startswith('media3-'):
            continue
        source = TV.parent / 'tools/java-dependencies' / dep['url'].split('/')[-1]
        if hashlib.sha256(source.read_bytes()).hexdigest() != dep['sha256']:
            parser.error('TV 依赖校验失败：' + dep['name'])
        shutil.copyfile(source, out / 'libs' / source.name)
        # AAR 已自带的动态库不再从基包重复合并。
        if source.suffix == '.aar':
            with zipfile.ZipFile(source) as aar:
                for name in aar.namelist():
                    if name.startswith('jni/armeabi-v7a/') and name.endswith('.so'):
                        (out / 'lib/armeabi-v7a' / Path(name).name).unlink(missing_ok=True)

# 仅改变测试包的启动入口和 Provider 授权域，保留原有 TV Activity。
ns = 'http://schemas.android.com/apk/res/android'
ET.register_namespace('android', ns)
a = '{' + ns + '}'
tree = ET.parse(TV / 'src/main/AndroidManifest.xml')
root = tree.getroot()
root.attrib.pop('package')
root.remove(root.find('uses-sdk'))
app = root.find('application')
tools = 'http://schemas.android.com/tools'
ET.register_namespace('tools', tools)
app.set('{' + tools + '}replace', 'android:label,android:allowBackup')
app.find('provider').set(a + 'authorities', '${applicationId}.updates')
ET.SubElement(app, 'activity', {a+'name': '.TvAdsActivity', a+'exported': 'false', a+'screenOrientation': 'landscape'})
ET.SubElement(app, 'activity', {a+'name': '.TvAdPreview', a+'exported': 'false', a+'screenOrientation': 'landscape'})
ET.SubElement(app, 'activity', {a+'name': '.TvInterstitialHost', a+'theme': '@android:style/Theme.Black.NoTitleBar.Fullscreen', a+'exported': 'false', a+'screenOrientation': 'landscape'})
for provider, suffix, xml in [('com.bytedance.sdk.openadsdk.TTFileProvider', 'TTFileProvider', 'file_paths'),
                              ('com.qq.e.comm.GDTFileProvider', 'gdt.fileprovider', 'gdt_file_path')]:
    node = ET.SubElement(app, 'provider', {a+'name': provider, a+'authorities': '${applicationId}.' + suffix,
                                         a+'exported': 'false', a+'grantUriPermissions': 'true'})
    ET.SubElement(node, 'meta-data', {a+'name': 'android.support.FILE_PROVIDER_PATHS', a+'resource': '@xml/' + xml})
tree.write(out / 'AndroidManifest.xml', encoding='utf-8', xml_declaration=True)
