package com.pilipala.wjcms;

import android.os.Build;
import android.os.SystemClock;
import java.io.IOException;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.UUID;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** 一次请求固定使用同一份 CMS 配置，避免中途切换广告位。 */
public final class TvAdSlot {
    public enum Format { Reward, Splash, Interstitial, Feed, Banner }
    private static final int[] TYPES = {4, 5, 3, 2, 1};
    private static final String REWARDS = CmsAccountClient.ROOT + "member/rewarded-video/apex/";
    public final Format format;
    public final String placementId, appId, slotId;
    private final String requestId = UUID.randomUUID().toString();

    private TvAdSlot(Format format, JSONObject item) throws JSONException {
        this.format = format;
        appId = item.getString("initId");
        placementId = item.getString("placementId");
        slotId = item.getString("slotId");
    }

    /** 按服务端平台优先级取第一条完整配置，不使用本地默认 ID。 */
    public static TvAdSlot fetch(CmsAccountSession session, int index, boolean preview) throws IOException, JSONException {
        if (session == null) return null;
        return select(preview ? session.adConfig() : session.pageAdConfig(), index);
    }

    public static TvAdSlot select(JSONObject config, int index) throws JSONException {
        if (config == null) return null;
        // 老版网关只返回已启用的平台和广告位数组。
        if (config.has("adsEnabled") && (!config.getBoolean("adsEnabled") || !config.getJSONObject("typeEnabled")
                .optBoolean(Format.values()[index].name().toLowerCase(java.util.Locale.ROOT)))) return null;
        JSONArray items = config.getJSONArray("items");
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.getJSONObject(i);
            if (item.optInt("adType") == TYPES[index] && "apexadx".equalsIgnoreCase(item.optString("provider"))
                    && item.optString("initId").matches("[0-9]{1,24}") && item.optString("placementId").matches("[0-9]{1,32}")
                    && item.optString("slotId").matches("[0-9a-fA-F-]{36}")) return new TvAdSlot(Format.values()[index], item);
        }
        return null;
    }

    /** 仅 CMS 收到登录凭证，SDK 使用服务端一次性会话号。 */
    public String begin(CmsAccountClient client, CmsAccountSession session) throws IOException {
        JSONObject body = CmsAccountClient.fields("requestId", requestId, "slotId", slotId, "placementId", placementId);
        JSONObject result = session.authorized(token -> client.request("POST", REWARDS + "sessions", token, body, false));
        String userId = result.optString("userId");
        if (!"pending".equals(result.optString("status")) || !userId.matches("[a-fA-F0-9]{32}")) throw new IOException();
        return userId;
    }

    /** 只有服务端完成两端交易校验并提交权益后才返回到账分钟数。 */
    public int confirm(CmsAccountClient client, CmsAccountSession session, String transId) throws IOException {
        JSONObject body = CmsAccountClient.fields("requestId", requestId, "transId", transId);
        JSONObject result = session.authorized(token -> client.request("POST", REWARDS + "confirm", token, body, false));
        return "completed".equals(result.optString("status")) ? result.optInt("rewardMinutes") : 0;
    }

    private static final Executor REPORTS = Executors.newSingleThreadExecutor();
    private CmsAccountSession account;
    private String scene;
    private long started;
    private boolean showReported;

    /** 只在业务页确认可见后关联预装设备，不改变原始展示日志与关闭时序 */
    public void confirmVisible(android.content.Context context) {
        android.content.Context app = context.getApplicationContext();
        // 与前面的 Show 依次经过账号和网络两个单线程队列，失败或预览不产生展示证明。
        CmsAccountSession.enqueue(() -> REPORTS.execute(() -> {
            if (showReported && !"Preview".equals(scene)) TvBoxUse.onShow(app, requestId);
        }));
    }

    /** 广告交互和激励会话共用同一请求号。 */
    public void startTracking(CmsAccountSession session, String scene) {
        this.account = session;
        this.scene = scene;
        started = SystemClock.elapsedRealtime();
        event("Request");
    }

    /** 只表示当前步骤成功，不表示已展示或已发奖。 */
    public void event(String stage) {
        report(stage, "None", null);
    }

    /** 先记录回调时间；账号队列只负责授权，网络上报不阻塞启动和验奖。 */
    public void report(String stage, String reason, String code) {
        if (account == null) return;
        long time = System.currentTimeMillis();
        long elapsed = SystemClock.elapsedRealtime() - started;
        CmsAccountSession.enqueue(() -> {
            try {
                JSONObject body = CmsAccountClient.fields("provider", "apexadx", "platform", "android-tv",
                        "sdkVersion", "2.3.0", "appId", appId, "slotId", slotId, "placementId", placementId,
                        "format", format.name(), "stage", stage, "reason", reason, "requestId", requestId,
                        "scene", scene, "deviceModel", Build.MANUFACTURER + " " + Build.MODEL);
                if (reason.equals("Sdk") || reason.equals("NoFill"))
                    body.put("errorCode", code != null && code.matches("[A-Za-z0-9_-]{1,24}") ? code : "unknown");
                body.put("elapsedMs", elapsed);
                body.put("eventTimeMs", time);
                String token = account.hasSession() ? account.authorized(access -> access) : null;
                REPORTS.execute(() -> {
                    try {
                        account.request("POST", CmsAccountClient.ROOT + "app/ad/event", token, body, true);
                        // 仅标记发送成功，是否匹配唯一有效日志仍由核验服务判断。
                        if ("Show".equals(stage) && "None".equals(reason)) showReported = true;
                    }
                    catch (IOException e) { android.util.Log.w("TvAdSlot", "广告事件上报失败: " + stage); }
                });
            } catch (IOException | JSONException e) {
                android.util.Log.w("TvAdSlot", "广告事件准备失败: " + stage);
            }
        });
    }
}
