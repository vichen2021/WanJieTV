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
    'com/google/zxing/WriterException.java': '''
package com.google.zxing;
public class WriterException extends Exception {}
''',
    'com/pilipala/marcomovie/TvQrInputHelper.java': '''
package com.pilipala.marcomovie;
public class TvQrInputHelper {
    static String last;
    static android.graphics.Bitmap renderQrBitmap(String url, int px) throws com.google.zxing.WriterException {
        assert px >= 320;
        last = url;
        return new android.graphics.Bitmap();
    }
}
''',
    'android/app/Activity.java': '''
package android.app;
public class Activity { public static final int RESULT_OK = -1; }
''',
    'android/os/Build.java': '''
package android.os;
public class Build { public static class VERSION { public static int SDK_INT; } }
''',
    'android/os/SystemClock.java': '''
package android.os;
public class SystemClock {
    public static long now;
    public static long elapsedRealtime() { return now; }
}
''',
    'android/content/ActivityNotFoundException.java': '''
package android.content;
public class ActivityNotFoundException extends RuntimeException {}
''',
    'android/content/DialogInterface.java': '''
package android.content;
public interface DialogInterface { int BUTTON_NEGATIVE = -2; }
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
    'android/graphics/Bitmap.java': '''
package android.graphics;
public class Bitmap {}
''',
    'android/graphics/Typeface.java': '''
package android.graphics;
public class Typeface { public static final int BOLD = 1; }
''',
    'android/graphics/BitmapFactory.java': '''
package android.graphics;
public class BitmapFactory {
    /** 模拟空图及无法解码的字节，测试不能展示空白二维码 */
    public static Bitmap decodeByteArray(byte[] b,int off,int len) {
        return len == 1 && b[off] == 1 ? new Bitmap() : null;
    }
}
''',
    'android/view/Gravity.java': '''
package android.view;
public class Gravity { public static final int CENTER = 17; }
''',
    'android/view/View.java': '''
package android.view;
public class View {
    public static final int VISIBLE = 0, GONE = 8;
    public int visibility = VISIBLE;
    public void setVisibility(int value) { visibility = value; }
}
''',
    'android/widget/TextView.java': '''
package android.widget;
public class TextView {
    public String text;
    public void setText(String value) { text = value; }
    public void setTypeface(Object face, int style) {}
    public void setLineSpacing(float extra, float scale) {}
}
''',
    'android/widget/LinearLayout.java': '''
package android.widget;
public class LinearLayout {
    public final java.util.List<TextView> labels = new java.util.ArrayList<>();
    public FrameLayout media;
    public void addView(TextView view) { labels.add(view); }
    public void addView(FrameLayout view) { media = view; }
}
''',
    'com/pilipala/marcomovie/BrandLogoLoaderView.java': '''
package com.pilipala.marcomovie;
public class BrandLogoLoaderView extends android.view.View {
    public android.widget.FrameLayout parent;
    public static final int SIZE_DP = 72;
    public BrandLogoLoaderView(Object context) {}
    public Object getParent() { return parent; }
}
''',
    'android/widget/FrameLayout.java': '''
package android.widget;
import com.pilipala.marcomovie.BrandLogoLoaderView;
public class FrameLayout {
    public FrameLayout() {}
    public FrameLayout(Object context) {}
    public BrandLogoLoaderView spinner;
    public ImageView image;
    public int reserve;
    public void setMinimumHeight(int height) { reserve = height; }
    public float density = 1f;
    public Object getContext() { return this; }
    public FrameLayout getResources() { return this; }
    public FrameLayout getDisplayMetrics() { return this; }
    public static class LayoutParams {
        final int width, height;
        public LayoutParams(int w, int h, int gravity) {
            assert gravity == android.view.Gravity.CENTER;
            width = w; height = h;
        }
    }
    public void addView(ImageView view, LayoutParams params) {
        assert params.width == -1 && params.height == -2;
        image = view;
    }
    public void addView(BrandLogoLoaderView bar, LayoutParams params) {
        assert spinner == null && params.width == 72 && params.height == 72;
        spinner = bar;
        bar.parent = this;
    }
    public void removeView(BrandLogoLoaderView bar) {
        assert spinner == bar;
        spinner = null;
        bar.parent = null;
    }
}
''',
    'android/widget/ImageView.java': '''
package android.widget;
public class ImageView extends android.view.View {
    private boolean adjust;
    public int displayed;
    public Object bitmap;
    public ImageView(Object context) {}
    /** 累计真正亮码次数，清空图片不算展示 */
    public void setImageBitmap(Object image) { bitmap = image; if (image != null) displayed++; }
    /** 记录图片是否随可见区域等比缩放 */
    public void setAdjustViewBounds(boolean value) { adjust = value; }
    /** 供弹窗布局检查读取实际设置 */
    public boolean getAdjustViewBounds() { return adjust; }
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
    public final JSONObject created = new JSONObject();
    public final JSONObject poll = new JSONObject();
    public int pollTime;
    public boolean pollFailed;
    public boolean includeCode;
    public final JSONObject code = new JSONObject().put("imageBase64","AQ==");
    public String skipped, status = "pending", pollStatus = "pending";
    public boolean createFailed, codeFailed, signed = true, signedOut, offline, configSigned, configTimeout;
    public int grants, recoveries, quotas, codes, polls;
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
        if (configTimeout) throw new java.net.SocketTimeoutException();
        configSigned = signed;
        return new JSONObject().put("items",items).put("typeEnabled",new JSONObject().put("reward",items.length()>0));
    }
    /** 模拟扫码各阶段独立响应，未配置的路径直接使测试失败 */
    public JSONObject rewardRequest(String method, String path, JSONObject body) throws IOException {
        if (path.equals("quota")) { assert signed; quotas++; return quota; }
        if (path.equals("xinghui/sessions")) {
            assert method.equals("POST") && body.getString("platform").equals("android-tv");
            assert body.get("includeCode") instanceof Boolean;
            assert body.getBoolean("preferQrLink");
            includeCode = body.getBoolean("includeCode");
            scans.add(body.getString("requestId"));
            if (createFailed) throw new IOException();
            return created.put("status",status);
        }
        if (path.endsWith("/skip")) {
            skipped = path.split("/")[1];
            return new JSONObject().put("status","completed");
        }
        // 即便最终小程序是 Rocom，取码和轮询也必须使用原会话。
        String session = "xinghui/sessions/" + scans.get(scans.size() - 1);
        assert method.equals("GET");
        if (path.endsWith("/code?preferQrLink=true")) {
            assert path.equals(session+"/code?preferQrLink=true");
            codes++;
            if (codeFailed) throw new IOException();
            return code;
        }
        assert path.equals(session);
        polls++;
        android.os.SystemClock.now += pollTime;
        if (pollFailed) throw new IOException();
        return poll.put("status",pollStatus);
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
