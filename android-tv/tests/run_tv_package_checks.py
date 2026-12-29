"""离线核对 TV 应用的登记包名，不执行打包或签名。"""
import inspect
from pathlib import Path
import re
import sys
import unittest
from unittest.mock import patch

TV = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(TV.parent / 'scripts'))
import build_android_tv as base
import build_wj_android_tv as variants


class TvPackageChecks(unittest.TestCase):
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
