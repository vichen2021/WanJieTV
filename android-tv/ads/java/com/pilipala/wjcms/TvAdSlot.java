package com.pilipala.wjcms;

import java.io.IOException;
import java.util.UUID;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** 一次预览固定使用同一份 CMS 配置，避免中途切换广告位。 */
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

    /** 复用电视端公开网关，不发送会员凭证、原始消息或设备信息。 */
    public void report(CmsAccountClient client, String stage, String reason, String code, long elapsedMs)
            throws IOException, JSONException {
        JSONObject body = CmsAccountClient.fields("provider", "apexadx", "platform", "android-tv",
                "sdkVersion", "2.3.0", "appId", appId, "slotId", slotId, "placementId", placementId, "format", format.name(),
                "stage", stage, "reason", reason);
        body.put("errorCode", code);
        body.put("elapsedMs", elapsedMs);
        client.request("POST", CmsAccountClient.ROOT + "app/app-ad-error", null, body, true);
    }
}
