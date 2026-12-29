"""离线核对 TV 应用的登记包名，不执行打包或签名。"""
import inspect
import json
from pathlib import Path
import re
import sys
import tempfile
import unittest
from unittest.mock import patch

TV = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(TV.parent / 'scripts'))
import build_android_tv as base
import build_wj_android_tv as variants


class TvPackageChecks(unittest.TestCase):
    def test_delivery_names(self):
        """安装包、更新信息和校验清单使用相同的中文版本名称，协议值保持不变。"""
        with tempfile.TemporaryDirectory() as out:
            for variant, label, sdk in [('direct', '标准版', 26), ('scan', '兼容版', 23)]:
                apk = Path(out) / variants.tv_apk_name('0.7.20', variant)
                self.assertEqual(apk.name, f'星汇影视TV-0.7.20-{label}.apk')
                result = dict(min_sdk=sdk, bytes=10240, sha256='a' * 64)
                variants.write_tv_metadata(apk, result, variant, True)
                metadata = json.loads(apk.with_suffix('.json').read_text(encoding='utf-8'))
                self.assertEqual(metadata['apk'], apk.name)
                self.assertEqual(metadata['extra']['tv']['variant'], variant)
                self.assertEqual(apk.with_suffix('.apk.sha256').read_text(encoding='utf-8'),
                                 result['sha256'] + '  ' + apk.name + '\n')

    def test_version_delivery(self):
        """校验扫码及直看分流使用最终文件的精确字节数、摘要和实际系统门槛"""
        scan = dict(min_sdk=23, bytes=10240, sha256='a' * 64)
        direct = dict(min_sdk=26, bytes=12345, sha256='b' * 64)
        self.assertEqual(variants.tv_version_extra(scan, 'scan', True)['tv'],
                         dict(variant='scan', minSdk=23, maxSdk=25, legacy=True,
                              sizeBytes=10240, sha256='a' * 64))
        self.assertNotIn('maxSdk', variants.tv_version_extra(scan, 'scan', False)['tv'])
        self.assertEqual(variants.tv_version_extra(direct, 'direct', True)['tv'],
                         dict(variant='direct', minSdk=26, legacy=False,
                              sizeBytes=12345, sha256='b' * 64))

    def test_reject_unpublishable_metadata(self):
        """超出服务端大小上限或没有真实摘要时，不生成无法分发的元数据"""
        limit = 128 * 1024 * 1024
        valid = dict(min_sdk=26, bytes=limit, sha256='a' * 64)
        self.assertEqual(variants.tv_version_extra(valid, 'direct', True)['tv']['sizeBytes'], limit)
        for invalid in (dict(valid, bytes=limit + 1), dict(valid, sha256='undefined')):
            with self.assertRaises(ValueError):
                variants.tv_version_extra(invalid, 'direct', True)

    def test_fixed_id(self):
        """基础包和广告构建只使用 ApexAdx 登记包名"""
        self.assertEqual(base.TV_APPLICATION_ID, 'com.bj.qmj.xh')
        self.assertFalse(inspect.signature(base.main).parameters)
        self.assertIn("'--rename-manifest-package', TV_APPLICATION_ID", inspect.getsource(base.main))
        # 调试包直接由 Gradle 构建，不能靠正式签名脚本修正包名。
        gradle = (TV / 'ads/build.gradle').read_text(encoding='utf-8')
        ids = re.findall(r'(?m)^\s*applicationId(?:Suffix)?\b.*$', gradle)
        self.assertEqual([line.strip() for line in ids], ["applicationId 'com.bj.qmj.xh'"])

    def test_manifest_before_signing(self):
        """扫码和直看分别验证待签名清单，错包名不能进入签名流程"""
        for entry in (base.main, variants.main):
            source = inspect.getsource(entry)
            self.assertLess(source.index('verify_tv_package('), source.index("'sign'"))
        # 仅模拟 aapt 的输出，测试无需 SDK、签名文件或真实安装包。
        with patch.object(base, 'run') as dump:
            dump.return_value = "package: name='com.bj.qmj.xh' versionCode='1'"
            self.assertEqual(base.verify_tv_package(Path('aligned.apk')), dump.return_value)
            for wrong in ('com.bj.qmj.xh.debug', 'com.pilipala.marcomovie', ''):
                dump.return_value = f"package: name='{wrong}' versionCode='1'"
                with self.assertRaises(RuntimeError):
                    base.verify_tv_package(Path('aligned.apk'))


if __name__ == '__main__':
    unittest.main()
