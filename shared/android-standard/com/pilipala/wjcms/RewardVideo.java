package com.pilipala.wjcms;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.text.SimpleDateFormat;
import java.util.Locale;
import java.util.TimeZone;
import java.util.UUID;
import org.json.JSONObject;

/** Member-scoped API calls, executed on the account worker. */
final class RewardVideo {
    private static final String ROOT = "/api/app/member/rewarded-video/";
    final CmsAccountSession account;
    final String member;
    final String platform;

    RewardVideo(CmsAccountSession account, String member, String platform) {
        this.account = account;
        this.member = member;
        this.platform = platform;
    }

    JSONObject fetch(String id, boolean create) throws IOException {
        if (!member.equals(account.verifiedMemberId())) throw new IOException("Account changed");
        String path = ROOT + "offer?platform=" + platform;
        JSONObject body = null;
        if (!id.isEmpty()) {
            if (!UUID.fromString(id).toString().equals(id)) throw new IOException("Invalid request ID");
            path = ROOT + "sessions";
            if (create) body = CmsAccountClient.fields("requestId", id, "platform", platform);
            else path += "/" + id;
        }
        final String target = path;
        final JSONObject payload = body;
        JSONObject row = account.authorized(token -> CmsAccountClient.requireObject(
                account.request(create ? "POST" : "GET", target, token, payload, false), "data"));
        if (!id.isEmpty() && !id.equalsIgnoreCase(row.optString("requestId")))
            throw new IOException("Unexpected session");
        return row;
    }

    static String duration(long minutes) {
        StringBuilder label = new StringBuilder();
        if (minutes >= 1440) label.append(minutes / 1440).append("天");
        if (minutes / 60 % 24 > 0) label.append(minutes / 60 % 24).append("小时");
        if (minutes % 60 > 0) label.append(minutes % 60).append("分钟");
        return label.toString();
    }

    static String https(String address) {
        try {
            URI uri = new URI(address);
            if ("https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null
                    && uri.getUserInfo() == null) return uri.toASCIIString();
        } catch (URISyntaxException ignored) {}
        return "";
    }

    static long expiry(String date) {
        // CMS timestamps are ISO 8601, with optional fractional seconds and UTC offset.
        String value = date.replaceFirst("\\.\\d+", "").replaceFirst("Z$", "+0000")
                .replaceFirst("([+-]\\d{2}):(\\d{2})$", "$1$2");
        if (value.length() == 19) value += "+0000";
        SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", Locale.US);
        format.setTimeZone(TimeZone.getTimeZone("UTC"));
        try { return format.parse(value).getTime(); }
        catch (java.text.ParseException invalid) { return 0; }
    }
}
