"""在 JVM 中运行实际 TV 激励入口，模拟不同系统、安装包、广告位与服务回执。"""
from pathlib import Path
import os
import subprocess
import tempfile

from android_compile_support import SUFFIX, resolve_jdk_bin
from java_dependencies import ensure_json_jar

tests = Path(__file__).resolve().parent
gate = tests.parent / 'src/main/java/com/pilipala/marcomovie/TvRewardGate.java'
jdk = resolve_jdk_bin()
jar = ensure_json_jar()

# 仅替代系统边界、账号网络与弹窗，使用生产代码完成渠道判定、回退与播放放行。
stubs = {
    'android/app/Activity.java': '''
package android.app;
public class Activity { public static final int RESULT_OK = -1; }
''',
    'android/os/Build.java': '''
package android.os;
public class Build { public static class VERSION { public static int SDK_INT; } }
''',
    'android/content/ActivityNotFoundException.java': '''
package android.content;
public class ActivityNotFoundException extends RuntimeException {}
''',
    'android/content/Intent.java': '''
package android.content;
import java.util.*;
public class Intent {
    public String target;
    public final Map<String,Object> extras = new HashMap<>();
    public Intent setClassName(Object activity, String name) { target = name; return this; }
    public Intent putExtra(String k, Object v) { extras.put(k,v); return this; }
    public boolean hasExtra(String k) { return extras.containsKey(k); }
    public String getStringExtra(String k) { return (String) extras.get(k); }
    public boolean getBooleanExtra(String k, boolean d) { return (boolean) extras.getOrDefault(k,d); }
}
''',
    'android/util/Base64.java': '''
package android.util;
public class Base64 {
    public static final int DEFAULT = 0;
    public static byte[] decode(String s, int flags) { return java.util.Base64.getDecoder().decode(s); }
}
''',
    'android/graphics/BitmapFactory.java': '''
package android.graphics;
public class BitmapFactory { public static Object decodeByteArray(byte[] b,int off,int len) { return b; } }
''',
    'android/widget/ImageView.java': '''
package android.widget;
public class ImageView {
    public ImageView(Object context) {}
    public void setImageBitmap(Object image) {}
    public void setAdjustViewBounds(boolean adjust) {}
}
''',
    'com/pilipala/wjcms/CmsAccountSession.java': '''
package com.pilipala.wjcms;
import java.io.IOException;
import java.util.*;
import org.json.*;
public class CmsAccountSession {
    public static class Profile { public String id = "test"; }
    public final Profile owner = new Profile();
    public final JSONArray items = new JSONArray();
    public final JSONObject quota = new JSONObject().put("configured", true)
            .put("dailyRemaining", 3).put("monthlyRemaining", 3);
    public final List<String> scans = new ArrayList<>();
    public String skipped, status = "pending";
    public boolean codeFailed, signed = true, signedOut, offline, configSigned;
    public int grants, recoveries, quotas;
    public static Runnable beforeWork;
    public static void enqueue(Runnable work) {
        if (beforeWork != null) { beforeWork.run(); beforeWork = null; }
        work.run();
    }
    public Profile displayProfile() { return signed ? owner : null; }
    public boolean hasSession() { return signed; }
    public Profile restoreOrRegister() throws IOException {
        recoveries++;
        if (offline) throw new IOException();
        signed = !signedOut;
        return displayProfile();
    }
    public JSONObject adConfig() throws IOException {
        configSigned = signed;
        return new JSONObject().put("items",items).put("typeEnabled",new JSONObject().put("reward",items.length()>0));
    }
    public JSONObject rewardRequest(String method, String path, JSONObject body) throws IOException {
        if (path.equals("quota")) { assert signed; quotas++; return quota; }
        if (path.equals("xinghui/sessions")) scans.add(body.getString("requestId"));
        if (path.endsWith("/code")) {
            if (codeFailed) throw new IOException();
            return new JSONObject().put("imageBase64","AQ==");
        }
        if (path.endsWith("/skip")) {
            skipped = path.split("/")[1];
            return new JSONObject().put("status","completed");
        }
        return new JSONObject().put("status",status);
    }
    public void rewardGranted() { grants++; }
}
''',
}

with tempfile.TemporaryDirectory() as directory:
    out = Path(directory)
    for relative, source in stubs.items():
        path = out / relative
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(source, encoding='utf8')
    subprocess.run([jdk / ('javac' + SUFFIX), '-encoding', 'UTF-8', '-cp', jar, '-d', out,
                    *out.rglob('*.java'), gate, tests / 'TvRewardGateChecks.java'], check=True)
    subprocess.run([jdk / ('java' + SUFFIX), '-ea', '-cp', os.pathsep.join([str(out), str(jar)]),
                    'com.pilipala.marcomovie.TvRewardGateChecks'], check=True)
