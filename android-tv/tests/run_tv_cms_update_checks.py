"""离线模拟 Android 安装信息、CMS 版本应答和网络，运行实际 TV 更新管理器。"""
from pathlib import Path
import os
import subprocess
import tempfile

from android_compile_support import SUFFIX, resolve_jdk_bin
from java_dependencies import ensure_json_jar

tests = Path(__file__).resolve().parent
src = tests.parent / 'src/main/java/com/pilipala/marcomovie'
jdk = resolve_jdk_bin()
jar = ensure_json_jar()

stubs = {
    'android/os/Looper': 'public class Looper { public static Looper getMainLooper(){ return null; } }',
    'android/os/Handler': '''
public class Handler {
    public Handler(Looper looper) {}
    public void post(Runnable task) { task.run(); }
}''',
    'android/os/Build': 'public class Build { public static class VERSION { public static int SDK_INT=30; } }',
    'android/content/Context': '''
public class Context {
    public final SharedPreferences prefs = new SharedPreferences();
    public final android.content.pm.PackageManager pm = new android.content.pm.PackageManager();
    public String getPackageName() { return pm.current.packageName; }
    public android.content.pm.PackageManager getPackageManager() { return pm; }
    public Context getApplicationContext() { return this; }
    public SharedPreferences getSharedPreferences(String name,int mode) { return prefs; }
    public java.io.File getCacheDir() { return new java.io.File("."); }
}''',
    'android/content/SharedPreferences': '''
public class SharedPreferences {
    private final java.util.Map<String,Object> map = new java.util.HashMap<>();
    public String getString(String key,String fallback) { return (String)map.getOrDefault(key, fallback); }
    public int getInt(String key,int fallback) { return (int)map.getOrDefault(key, fallback); }
    public long getLong(String key,long fallback) { return (long)map.getOrDefault(key, fallback); }
    public boolean contains(String key) { return map.containsKey(key); }
    public SharedPreferences edit() { return this; }
    public SharedPreferences putString(String key,String value) { map.put(key,value); return this; }
    public SharedPreferences putInt(String key,int value) { map.put(key,value); return this; }
    public SharedPreferences putLong(String key,long value) { map.put(key,value); return this; }
    public SharedPreferences remove(String key) { map.remove(key); return this; }
    public void apply() {}
}''',
    'android/content/pm/PackageManager': '''
public class PackageManager {
    public static int GET_SIGNING_CERTIFICATES=1, GET_SIGNATURES=2, GET_META_DATA=4;
    public final PackageInfo current=new PackageInfo(130), next=new PackageInfo(131);
    public static class NameNotFoundException extends Exception {}
    public PackageInfo getPackageInfo(String pkg,int flags){return current;}
    public PackageInfo getPackageArchiveInfo(String path,int flags){return next;}
    public ApplicationInfo getApplicationInfo(String pkg,int flags) throws NameNotFoundException {
        return current.applicationInfo;
    }
}''',
    'android/content/pm/ApplicationInfo': '''
public class ApplicationInfo {
    public int minSdkVersion = 23;
    public ApplicationInfo metaData = this;
    public String edition = "tv";
    public String getString(String key){return edition;}
}''',
    'android/content/pm/PackageInfo': '''
public class PackageInfo {
    public String packageName="com.bj.qmj.xh", versionName;
    public int versionCode;
    public ApplicationInfo applicationInfo = new ApplicationInfo();
    public Signature[] signatures = {new Signature()};
    public PackageInfo signingInfo=this;
    public PackageInfo(int code){versionCode=code; versionName="v"+code;}
    public boolean hasMultipleSigners(){return false;}
    public Signature[] getApkContentsSigners(){return signatures;}
    public Signature[] getSigningCertificateHistory(){return signatures;}
}''',
    'android/content/pm/Signature': '''
public class Signature {
    public String value = "same";
    public String toCharsString(){return value;}
}''',
    'com/pilipala/wjcms/CmsNoticeConfig': '''
public class CmsNoticeConfig {
    public static CmsNoticeConfig client(android.content.Context c){return new CmsNoticeConfig();}
    public boolean isConfigured(){return true;}
}''',
    'com/pilipala/wjcms/CmsAppServices': '''
public class CmsAppServices {
    public Version next;
    public Version version(){return next;}
    public static class Version {
        public boolean supported=true, updateAvailable=true, required, noticeUpdate;
        public int code=131, minSdk=23;
        public long sizeBytes=3;
        public String name="v131", notes="", browserDownload="", downloadUrl="", backupDownloadUrl="";
        public String sha256="ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";
    }
}''',
    'com/pilipala/marcomovie/CmsAccountScreen': '''
import com.pilipala.wjcms.CmsAppServices;
class CmsAccountScreen {
    static CmsAppServices api=new CmsAppServices();
    static CmsAppServices services(android.content.Context c){return api;}
}
class AppLog { static void w(String tag,String msg,Exception error) {} }
''',
}

with tempfile.TemporaryDirectory(prefix='tv-cms-update-') as directory:
    out = Path(directory)
    files = [src / (name + '.java') for name in ('UpdateManager', 'UpdatePolicy', 'UpdateRelease')]
    for name, body in stubs.items():
        path = out / (name + '.java')
        path.parent.mkdir(parents=True, exist_ok=True)
        package = name.rsplit('/', 1)[0].replace('/', '.')
        path.write_text('package ' + package + ';\n' + body, encoding='utf-8')
        files.append(path)
    subprocess.run([jdk / ('javac' + SUFFIX), '-encoding', 'UTF-8', '-cp', jar, '-d', out,
                    *files, tests / 'TvCmsUpdateChecks.java'], check=True)
    subprocess.run([jdk / ('java' + SUFFIX), '-cp', str(out) + os.pathsep + str(jar),
                    'com.pilipala.marcomovie.TvCmsUpdateChecks'], cwd=out, check=True)
