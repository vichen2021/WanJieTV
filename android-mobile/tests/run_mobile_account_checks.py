"""使用完整手机构建中的真实账号类验证自动注册与会话生命周期，无网络请求。"""
import argparse
import os
from pathlib import Path
import subprocess
import tempfile

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--scratch', type=Path, required=True)
parser.add_argument('--jdk', type=Path, required=True)
args = parser.parse_args()
tests = Path(__file__).resolve().parent
repo = tests.parents[1]
work = Path(tempfile.mkdtemp(prefix='account-', dir=args.scratch.resolve()))
classes = work / 'classes'
classes.mkdir()
sources = list((tests / 'lib/aosp-json/src').rglob('*.java')) + list((tests / 'lib/aosp-json/annotations').rglob('*.java'))
sources.append(tests / 'MobileAutomaticAccountChecks.java')
argfile = work / 'sources.args'
argfile.write_text('\n'.join('"' + p.as_posix() + '"' for p in sources), encoding='utf-8')
app = repo / 'android-mobile/build/classes'
deps = (repo / 'android-mobile/build/javac-classpath.txt').read_text(encoding='utf-8').strip()
cp = str(app) + os.pathsep + deps
jdk = args.jdk.resolve() / 'bin'
env = dict(os.environ, TEMP=str(work), TMP=str(work))
subprocess.run([str(jdk / 'javac'), '-J-XX:-UsePerfData', '-proc:none', '-encoding', 'UTF-8', '-source', '8', '-target', '8', '-Xlint:-options', '-cp', cp, '-d', str(classes), '@' + str(argfile)], env=env, check=True)
subprocess.run([str(jdk / 'java'), '-XX:-UsePerfData', '-Dfile.encoding=UTF-8', '-Dstdout.encoding=UTF-8', '-Dstderr.encoding=UTF-8', '-cp', str(classes) + os.pathsep + cp, 'com.pilipala.wjcms.MobileAutomaticAccountChecks'], env=env, check=True)
