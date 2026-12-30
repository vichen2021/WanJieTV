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
    # 保留真实的账号队列和广告上报，只替换 JVM 测试进程没有的 Android 设备接口。
    stubs = {
        'Build': 'package android.os; public class Build { public static String MANUFACTURER="Android", MODEL="TV"; }',
        'SystemClock': 'package android.os; public class SystemClock { public static long elapsedRealtime(){ return System.nanoTime()/1000000; } }',
        'Log': 'package android.util; public class Log { public static int w(String k, String v){ throw new AssertionError(v); } }',
        'Context': 'package android.content; public class Context { public Context getApplicationContext(){ return this; } }',
        'TvBoxUse': 'package com.pilipala.wjcms; class TvBoxUse { static void onShow(android.content.Context a, String s){ throw new AssertionError(); } }',
    }
    for name, code in stubs.items():
        (Path(classes) / (name + '.java')).write_text(code, encoding='utf-8')
    subprocess.run([JDK / 'bin' / ('javac' + EXE), '-encoding', 'UTF-8', '-d', classes,
                    '-cp', JSON, *Path(classes).glob('*.java'), SOURCE / 'Json.java', SOURCE / 'Warehouse.java',
                    SOURCE / 'WebdavBindCrypto.java', TV.parent / 'marcomovie/Cms.java', TV.parent / 'marcomovie/RequestScope.java',
                    *(TV / (name + '.java') for name in CLASSES), TESTS.parent / 'ads/java/com/pilipala/wjcms/TvAdSlot.java', TESTS / 'WjysGatewayChecks.java'], check=True)
    subprocess.run([JDK / 'bin' / ('java' + EXE), '-cp', os.pathsep.join((classes, str(JSON))), 'com.pilipala.wjcms.WjysGatewayChecks',
                    '--offline' if sys.argv[1] == '--offline' else str(int(sys.argv[1]))], check=True)
