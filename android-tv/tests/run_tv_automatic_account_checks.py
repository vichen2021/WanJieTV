"""编译实际 TV 账号实现并验证启动登录恢复，不依赖广告 SDK 或其他端源码。"""
import os
from pathlib import Path
import subprocess
import tempfile
from java_dependencies import ensure_json_jar

tests = Path(__file__).resolve().parent
source = tests.parent / 'src/main/java/com/pilipala/wjcms'
jdk = Path(os.environ.get('MARCOMOVIE_JDK', os.environ.get('JAVA_HOME', 'missing-jdk')))
suffix = '.exe' if os.name == 'nt' else ''
jar = ensure_json_jar()
with tempfile.TemporaryDirectory() as out:
    subprocess.run([jdk/'bin'/('javac'+suffix), '-encoding','UTF-8','-cp',jar,'-d',out,
        *(source/(name+'.java') for name in ['CmsNoticeClient','CmsAccountClient','CmsAccountSession','CmsLibrary']),
        tests.parents[1]/'shared/java/com/pilipala/source/WebdavBindCrypto.java',
        tests/'TvAutomaticAccountChecks.java'], check=True)
    subprocess.run([jdk/'bin'/('java'+suffix),'-cp',os.pathsep.join([out,str(jar)]),
        'com.pilipala.wjcms.TvAutomaticAccountChecks'],check=True)
