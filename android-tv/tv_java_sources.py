"""Use identical TV sources in the APK builder and Android JVM checks."""
from pathlib import Path


def java_sources(root: Path) -> list[Path]:
    tv = root / 'android-tv/src/main/java'
    # TV uses the product gateway and the TV account screen. Other editions keep shared flows.
    excluded = {'CmsAccountPanel', 'RewardVideo', 'RewardVideoCode', 'RewardVideoView'}
    excluded.update(f.stem for f in (tv / 'com/pilipala/wjcms').glob('Cms*.java'))
    sources = sorted(tv.rglob('*.java'))
    for base in (root / 'shared/java', root / 'shared/android-standard'):
        omitted = {base / 'com/pilipala/wjcms' / (name + '.java') for name in excluded}
        sources += sorted(set(base.rglob('*.java')) - omitted)
    return sources
