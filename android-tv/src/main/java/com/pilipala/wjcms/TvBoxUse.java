package com.pilipala.wjcms;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.net.Uri;
import android.os.Bundle;
import android.os.SystemClock;
import java.util.UUID;
import org.json.JSONObject;

/** 正式播放首帧和广告展示分别异步核验。无对应固件、联调包或网络异常均不影响播放。 */
public final class TvBoxUse {
    private static final String PROVIDER = "com.bj.qmj.boxidentity";
    private static final String PATH = "/api/public/products/wjys/cinema/tv-box/";
    private static long nextAttempt;
    private static final java.util.concurrent.Executor SHOWS = java.util.concurrent.Executors.newSingleThreadExecutor();

    private TvBoxUse() {}

    /** 与广告和登录复用同一来源的随机安装标识；它不代表盒子资产。 */
    public static synchronized String installation(Context context, String origin) {
        SharedPreferences preferences = context.getSharedPreferences("cms_installation", 0);
        String id = preferences.getString(origin, null);
        if (id == null) {
            id = UUID.randomUUID().toString();
            preferences.edit().putString(origin, id).apply();
        }
        return id;
    }

    /** 首帧核验只在当前进程成功一次，失败不影响正片。 */
    public static synchronized void onPlayback(Context context) {
        if (SystemClock.elapsedRealtime() < nextAttempt) return;
        nextAttempt = SystemClock.elapsedRealtime() + 60_000;
        Context app = context.getApplicationContext();
        new Thread(() -> {
            if (prove(app, null)) {
                synchronized (TvBoxUse.class) { nextAttempt = Long.MAX_VALUE; }
            }
        }, "tv-box-use").start();
    }

    /** 展示核验独立排队，不能堵塞广告日志、会员验奖或播放器。 */
    static void onShow(Context app, String request) {
        SHOWS.execute(() -> prove(app, request));
    }

    /** 只向包内网关提交用途固定的挑战签名；无系统组件或网络不可用时放弃归因。 */
    private static boolean prove(Context app, String request) {
        if (!"com.bj.qmj.xh".equals(app.getPackageName())
                || (app.getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0) return false;
        try {
            PackageManager pm = app.getPackageManager();
            ProviderInfo provider = pm.resolveContentProvider(PROVIDER, 0);
            if (provider == null || !PROVIDER.equals(provider.packageName)
                    || (provider.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) == 0
                    || pm.checkSignatures(provider.packageName, app.getPackageName()) != PackageManager.SIGNATURE_MATCH) return false;
            // 仅使用随包配置的 HTTPS 网关，不使用片源 URL、会员令牌或自定义站点。
            CmsAccountClient client = new CmsAccountClient(CmsNoticeConfig.origin(app), null, null);
            if (client.originKey().isEmpty()) return false;
            Uri uri = Uri.parse("content://" + PROVIDER);
            Bundle identity = app.getContentResolver().call(uri, "identity", null, null);
            if (identity == null || identity.getString("boxNo") == null) return false;
            String id = installation(app, client.originKey());
            JSONObject body = CmsAccountClient.fields("boxNo", identity.getString("boxNo"), "installation", id);
            if (request != null) body.put("showRequest", request);
            String challenge = client.request("POST", PATH + "challenge", null, body, false).getString("challenge");
            if (!challenge.startsWith(request == null ? "tv-use-v1:" : "tv-show-v1:")) return false;
            Bundle proof = app.getContentResolver().call(uri, "sign", challenge, null);
            if (proof == null) return false;
            client.request("POST", PATH + "use", null, CmsAccountClient.fields("installation", id,
                    "showRequest", request, "challenge", challenge, "publicKey", proof.getString("publicKey"),
                    "signature", proof.getString("signature")), true);
            return true;
        } catch (Exception unavailable) {
            // 不展示错误，也不记录资产身份或签名。
            return false;
        }
    }
}
