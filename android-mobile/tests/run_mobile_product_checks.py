"""在指定工单目录，用已编译的真实手机类运行离线行为回归；不安装、不签名、不访问网络。"""
import argparse
import ast
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import xml.etree.ElementTree as ET


# 只替换宿主窗口、系统偏好和账号状态输入；产品网关 DTO、片源判定与手机业务仍为真实类。
STUBS = {
    "android/content/Context": "public class Context {}",
    "android/net/Uri": "public class Uri { private String value; public static Uri parse(String s){Uri u=new Uri();u.value=s;return u;} public String toString(){return value;} }",
    "android/content/Intent": "public class Intent { public static final String ACTION_VIEW=\"android.intent.action.VIEW\"; public final android.net.Uri data; public Intent(String action, android.net.Uri uri){data=uri;} }",
    "android/content/ActivityNotFoundException": "public class ActivityNotFoundException extends RuntimeException {}",
    "android/view/View": """public class View { public interface OnClickListener { void onClick(View v); }
        private OnClickListener click; public void setOnClickListener(OnClickListener l){click=l;}
        public boolean performClick(){if(click==null)return false;click.onClick(this);return true;} }""",
    "android/widget/Button": "public class Button extends android.view.View {}",
    "android/app/Activity": "public class Activity extends android.content.Context {}",
    "android/os/Looper": "public class Looper { public static Looper getMainLooper(){return null;} }",
    "android/os/Handler": "public class Handler { public Handler(Looper l){} public boolean post(Runnable r){r.run();return true;} }",
    "android/os/Bundle": "public class Bundle { public String edition; public String getString(String key){return key.equals(\"com.pilipala.marcomovie.EDITION\") ? edition : null;} }",
    "android/content/pm/ApplicationInfo": "public class ApplicationInfo { public String packageName; public android.os.Bundle metaData; }",
    "android/content/pm/PackageManager": """public class PackageManager {
        public String pkg="com.pilipala.marcomovie", edition;
        public ApplicationInfo getApplicationInfo(String name,int flags){
            ApplicationInfo i=new ApplicationInfo(); i.packageName=pkg;
            if(edition!=null){i.metaData=new android.os.Bundle(); i.metaData.edition=edition;} return i;
        }
    }""",
    "com/pilipala/wjcms/CmsAccountSession": """public class CmsAccountSession {
        public boolean saved; public String verified=""; public static Runnable queued;
        public boolean hasSession(){return saved;} public String verifiedMemberId(){return verified;}
        public static void enqueue(Runnable r){if(queued!=null)throw new AssertionError("unexpected enqueue");queued=r;}
        public static void drain(){Runnable r=queued;queued=null;r.run();}
        public CmsLibrary library(){throw new AssertionError("stale owner reached the member library");}
    }""",
}


def check_wiring(tests, app):
    """核对手机清单及正式编译源集合，不执行发布脚本或广告 SDK。"""
    root = tests.parents[1]
    android = "{http://schemas.android.com/apk/res/android}"
    manifest = ET.parse(tests.parent / "src/main/AndroidManifest.xml").getroot()
    assert manifest.find("application").get(android + "label") == "@string/mm_app_name"
    for variant, expected in (("main", "Marco Movie"), ("product", "星汇影视")):
        values = ET.parse(tests.parent / f"src/{variant}/res/values/mm_brand.xml")
        assert values.findtext("string[@name='mm_app_name']") == expected, variant
    # 产品资源覆盖须包含旧版及自适应图标，避免仅首页改名而桌面仍显示旧图标。
    product = tests.parent / "src/product/res"
    assert manifest.find("application").get(android + "roundIcon") == "@mipmap/mm_launcher"
    for density in ("mdpi", "hdpi", "xhdpi", "xxhdpi", "xxxhdpi"):
        launcher = ET.parse(product / f"mipmap-{density}/mm_launcher.xml").getroot()
        assert any(n.get(android + "drawable") == "@drawable/mm_tv_foreground" for n in launcher)
        assert (product / f"drawable-{density}/mm_tv_foreground.png").is_file()
    for version in (26, 33):
        launcher = ET.parse(product / f"mipmap-anydpi-v{version}/mm_launcher.xml").getroot()
        assert launcher.tag == "adaptive-icon"
        assert launcher.find("foreground").get(android + "drawable") == "@drawable/tv_launcher_foreground_centered"
    assert (product / "drawable-nodpi/logo_mark.png").is_file()
    assert manifest.get("package") == "com.pilipala.marcomovie"
    assert any(n.get(android + "name") == "com.pilipala.marcomovie.EDITION" and n.get(android + "value") == "mobile"
               for n in manifest.findall("application/meta-data"))
    builder = (root / "scripts/build_android_mobile.py").read_text(encoding="utf-8")
    sources = [ast.unparse(n.value) for n in ast.walk(ast.parse(builder)) if isinstance(n, ast.Assign)
               and any(isinstance(t, ast.Name) and t.id == "sources" for t in n.targets)]
    assert len(sources) == 1 and all(k in sources[0] for k in ("SRC", "shared/java", "generated"))
    assert not any(k in sources[0] for k in ("shared/android-standard", "android-tv", "lite/"))
    package = tests.parent / "src/main/java/com/pilipala/marcomovie"
    account = (package / "CmsAccountScreen.java").read_text(encoding="utf-8")
    assert "RewardVideo" not in account and "setProfileExtra(" not in account
    assert not list(app.glob("com/pilipala/wjcms/Reward*.class"))
    services = (root / "shared/java/com/pilipala/wjcms/CmsAppServices.java").read_text(encoding="utf-8")
    assert "&includeAds=false" in services
    print("PASS: mobile manifest, generic/product brand resources, product source set, old reward entry excluded, startup ads off", flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--scratch", type=Path, required=True, help="仓库外的工单临时目录")
    parser.add_argument("--classes", type=Path, required=True, help="同一版本的手机、R 和 shared/java 已编译目录")
    parser.add_argument("--classpath-file", type=Path, required=True, help="编译使用的 Android SDK、依赖 JAR 绝对路径，以系统分隔符相连")
    parser.add_argument("--jdk", type=Path, required=True)
    args = parser.parse_args()
    tests = Path(__file__).resolve().parent
    output = args.scratch.resolve() / "mobile-product-checks"
    if output.is_relative_to(tests.parents[1]):
        parser.error("工单临时目录不能位于项目源码内")
    app = args.classes.resolve()
    if not (app / "com/pilipala/marcomovie/MobileCmsStartup.class").is_file():
        parser.error("请先编译当前工作树的手机端和共享层")
    check_wiring(tests, app)
    output.mkdir(parents=True, exist_ok=True)
    # 每次使用新的工单内目录，避免上次删除或改名的测试替身残留在 classpath。
    work = Path(tempfile.mkdtemp(prefix="jvm-", dir=output))
    deps = args.classpath_file.read_text(encoding="utf-8").strip()
    jdk = args.jdk.resolve() / "bin"
    env = {**os.environ, **{k: str(work) for k in ("TMP", "TEMP", "TMPDIR")}, "PYTHONDONTWRITEBYTECODE": "1"}
    out = work / "classes"
    out.mkdir(parents=True, exist_ok=True)
    sources = work / "src"
    for folder in ("src", "annotations"):
        shutil.copytree(tests / "lib/aosp-json" / folder, sources, dirs_exist_ok=True)
    for file in (tests / "product-fixture").glob("*.java"):
        shutil.copyfile(file, sources / file.name)
    for name, code in STUBS.items():
        file = sources / (name + ".java")
        file.parent.mkdir(parents=True, exist_ok=True)
        package = name.rsplit("/", 1)[0].replace("/", ".")
        file.write_text(f"package {package};\n{code}\n", encoding="utf-8")
    argfile = work / "fixture.args"
    argfile.write_text("\n".join(f'"{p.relative_to(work).as_posix()}"' for p in sources.rglob("*.java")), encoding="utf-8")
    cp = str(app) + os.pathsep + deps
    subprocess.run([str(jdk / "javac"), "-J-XX:-UsePerfData", f"-J-Djava.io.tmpdir={work}", "-proc:none",
                    "-encoding", "UTF-8", "-source", "8", "-target", "8", "-Xlint:-options", "-cp", cp,
                    "-d", "classes", "@fixture.args"], cwd=work, env=env, check=True)
    subprocess.run([str(jdk / "java"), "-XX:-UsePerfData", f"-Djava.io.tmpdir={work}", "-cp",
                    str(out) + os.pathsep + cp, "com.pilipala.marcomovie.MobileProductChecks"],
                   cwd=work, env=env, check=True)


if __name__ == "__main__":
    main()
