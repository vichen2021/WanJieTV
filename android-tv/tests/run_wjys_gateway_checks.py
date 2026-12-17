"""Compile the actual TV transport, then exercise a local CMS Gateway with its temporary TLS certificate."""
import os
from pathlib import Path
from java_dependencies import ensure_json_jar
import subprocess
import sys
import tempfile

TESTS = Path(__file__).resolve().parent
TV = TESTS.parent / 'src/main/java/com/pilipala/wjcms'
JDK = Path(os.environ.get('MARCOMOVIE_JDK', os.environ.get('JAVA_HOME', 'missing-jdk')))
EXE = '.exe' if os.name == 'nt' else ''
CLASSES = ('CmsNoticeClient', 'CmsAccountClient', 'CmsAccountSession', 'CmsAppServices', 'CmsLibrary')
JSON = ensure_json_jar()
SOURCE = TESTS.parents[1] / 'shared/java/com/pilipala/source'
with tempfile.TemporaryDirectory() as classes:
    subprocess.run([JDK / 'bin' / ('javac' + EXE), '-encoding', 'UTF-8', '-d', classes,
                    '-cp', JSON, SOURCE / 'Json.java', SOURCE / 'Warehouse.java',
                    TV.parent / 'marcomovie/Cms.java', TV.parent / 'marcomovie/RequestScope.java',
                    *(TV / (name + '.java') for name in CLASSES), TESTS.parent / 'ads/java/com/pilipala/wjcms/TvAdSlot.java', TESTS / 'WjysGatewayChecks.java'], check=True)
    subprocess.run([JDK / 'bin' / ('java' + EXE), '-cp', os.pathsep.join((classes, str(JSON))), 'com.pilipala.wjcms.WjysGatewayChecks',
                    '--offline' if sys.argv[1] == '--offline' else str(int(sys.argv[1]))], check=True)
