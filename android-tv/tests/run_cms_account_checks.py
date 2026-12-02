"""Check native account operations against deterministic rows and an optional HTTPS fixture."""

import os
from pathlib import Path
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[2]
TESTS = ROOT / 'android-tv/tests'
SHARED = ROOT / 'shared/java/com/pilipala/wjcms'
JDK = Path(os.environ.get('MARCOMOVIE_JDK', os.environ.get('JAVA_HOME', 'missing-jdk')))
EXE = '.exe' if os.name == 'nt' else ''

with tempfile.TemporaryDirectory() as classes:
    subprocess.run(
        [JDK / 'bin' / ('javac' + EXE), '-encoding', 'UTF-8', '-d', classes,
         *sorted((TESTS / 'lib/aosp-json').rglob('*.java')),
         SHARED / 'CmsNoticeClient.java', SHARED / 'CmsAccountClient.java',
         ROOT / 'shared/android-standard/com/pilipala/wjcms/RewardVideo.java',
         SHARED / 'CmsAccountSession.java', SHARED / 'CmsAppServices.java', SHARED / 'CmsLibrary.java', TESTS / 'CmsAccountChecks.java'],
        check=True,
    )
    subprocess.run(
        [JDK / 'bin' / ('java' + EXE), '-cp', classes,
         'com.pilipala.wjcms.CmsAccountChecks', *sys.argv[1:]],
        check=True,
    )
