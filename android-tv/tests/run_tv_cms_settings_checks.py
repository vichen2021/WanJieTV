"""Run the TV settings policy checks on the JVM with the real Android sources."""
import os
from pathlib import Path
import subprocess
import tempfile

from android_compile_support import SUFFIX, compile_real_android_sources, resolve_jdk_bin

with tempfile.TemporaryDirectory(prefix="tv-cms-settings-") as tmp:
    work = Path(tmp)
    runtime = compile_real_android_sources(
        classes_dir=work / "classes",
        work_dir=work,
        test_sources=[Path(__file__).resolve().with_name("TvCmsSettingsChecks.java")],
    )
    subprocess.run([
        resolve_jdk_bin() / ("java" + SUFFIX), "-ea", "-cp", os.pathsep.join(map(str, runtime)),
        "com.pilipala.marcomovie.TvCmsSettingsChecks",
    ], check=True)
