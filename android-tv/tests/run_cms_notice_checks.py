"""Compile and run the Android notice checks against the vendored AOSP JSON implementation."""

import os
from pathlib import Path
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[2]
TESTS = ROOT / 'android-tv/tests'
JDK = Path(os.environ.get('MARCOMOVIE_JDK', os.environ.get('JAVA_HOME', 'missing-jdk')))
EXE = '.exe' if os.name == 'nt' else ''

with tempfile.TemporaryDirectory() as classes:
    subprocess.run(
        [JDK / 'bin' / ('javac' + EXE), '-encoding', 'UTF-8', '-d', classes,
         *sorted((TESTS / 'lib/aosp-json').rglob('*.java')),
         ROOT / 'shared/java/com/pilipala/wjcms/CmsNoticeClient.java',
         ROOT / 'android-tv/src/main/java/com/pilipala/marcomovie/RequestScope.java',
         TESTS / 'CmsNoticeChecks.java', TESTS / 'NoticeRequestScopeChecks.java'],
        check=True,
    )
    subprocess.run(
        [JDK / 'bin' / ('java' + EXE), '-cp', classes,
         'com.pilipala.wjcms.CmsNoticeChecks', *sys.argv[1:]],
        check=True,
    )
    subprocess.run(
        [JDK / 'bin' / ('java' + EXE), '-cp', classes,
         'com.pilipala.marcomovie.NoticeRequestScopeChecks'],
        check=True,
    )
