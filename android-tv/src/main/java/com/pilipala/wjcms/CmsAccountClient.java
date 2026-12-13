package com.pilipala.wjcms;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.util.regex.Pattern;
import javax.net.ssl.HttpsURLConnection;
import org.json.JSONException;
import org.json.JSONObject;

/** Account calls are restricted to the packaged CMS HTTPS origin. */
public final class CmsAccountClient {
    static final String ROOT = "/api/public/products/wjys/";
    private static final String PREFIX = ROOT + "member/member-auth/";
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9._~+/=-]{1,8192}");

    interface ConnectionFactory {
        HttpsURLConnection open(URL target) throws IOException;
    }

    public static final class Failure extends IOException {
        public final boolean expired;
        public final boolean rejected;

        Failure(boolean expired, boolean rejected) {
            super("CMS account request failed");
            this.expired = expired;
            this.rejected = rejected;
        }
    }

    public static final class Profile {
        public final String id;
        public final String memberName;
        public final String nickName;
        public final String groupName;
        public final String portrait;
        public final String email;
        public final String endTime;

        Profile(JSONObject data) throws Failure {
            id = CmsNoticeClient.text(data, "id");
            memberName = CmsNoticeClient.text(data, "phone");
            nickName = CmsNoticeClient.text(data, "nick");
            groupName = data.optBoolean("isMember") ? "会员" : "";
            portrait = CmsNoticeClient.text(data, "avatar");
            endTime = CmsNoticeClient.text(data, "endTime");
            email = CmsNoticeClient.text(data, "email");
            if (id.isEmpty()) throw new Failure(false, false);
        }
    }

    static final class Credentials {
        final String access;
        final String refresh;
        final String memberId;

        Credentials(JSONObject data) throws Failure {
            access = CmsNoticeClient.text(data, "token");
            refresh = CmsNoticeClient.text(data, "refreshToken");
            memberId = CmsNoticeClient.text(data, "memberId");
            if (!validToken(access) || !validToken(refresh) || memberId.isEmpty())
                throw new Failure(false, false);
        }
    }

    private final URL origin;
    private final ConnectionFactory factory;
    private final CmsNoticeClient.ConnectionConfigurer configure;
    private final CmsNoticeClient.ConnectionCloser close;

    public CmsAccountClient(
            String origin,
            CmsNoticeClient.ConnectionConfigurer configure,
            CmsNoticeClient.ConnectionCloser close) {
        this(
                origin,
                new ConnectionFactory() {
                    @Override
                    public HttpsURLConnection open(URL target) throws IOException {
                        return (HttpsURLConnection) target.openConnection();
                    }
                },
                configure,
                close);
    }

    CmsAccountClient(
            String origin,
            ConnectionFactory factory,
            CmsNoticeClient.ConnectionConfigurer configure,
            CmsNoticeClient.ConnectionCloser close) {
        this.origin = CmsNoticeClient.endpoint(origin, "");
        this.factory = factory;
        this.configure = configure;
        this.close = close;
    }

    public String originKey() {
        return origin == null ? "" : origin.toExternalForm();
    }

    static boolean validToken(String token) {
        return token != null && TOKEN.matcher(token).matches();
    }

    String fetchPublishedConfig(String url) throws IOException {
        URL target = new URL(url);
        String path = target.getPath();
        if (!path.matches(ROOT + "cinema/tvbox/[a-zA-Z0-9_-]{1,80}/config")
                || !url.equals(new URL(origin, path).toExternalForm()))
            throw new IOException("Invalid official content service address");
        HttpsURLConnection connection = factory.open(target);
        try {
            if (configure != null) configure.configure(connection);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestProperty("X-CMS-Client", "wjys-app");
            connection.setConnectTimeout(5000);
            connection.setReadTimeout(5000);
            connection.setUseCaches(false);
            connection.setRequestProperty("Accept", "application/json");
            int maxBytes = 4 * 1024 * 1024;
            if (connection.getResponseCode() != 200 || connection.getContentLength() > maxBytes)
                throw new IOException("Official content service response unavailable");
            InputStream input = connection.getInputStream();
            try { return CmsNoticeClient.readBody(input, maxBytes); }
            finally { input.close(); }
        } finally {
            if (close == null) connection.disconnect();
            else close.close(connection);
        }
    }

    void sendSms(String phone) throws IOException {
        JSONObject body = fields("phone", phone);
        try { body.put("type", 1); } catch (JSONException invalid) { throw new IOException(invalid); }
        request("POST", PREFIX + "send-sms", null, body, false);
    }

    Credentials login(String phone, String code) throws IOException {
        return new Credentials(request("POST", PREFIX + "phone-login", null,
                fields("phone", phone, "code", code), false));
    }

    Credentials refresh(String token) throws IOException {
        return new Credentials(request("POST", PREFIX + "refresh-token", null,
                fields("refreshToken", token), false));
    }

    Profile profile(String token) throws IOException {
        return new Profile(request("GET", PREFIX + "info", token, null, false));
    }

    void logout(String token, String refresh) throws IOException {
        request("POST", PREFIX + "logout", token, fields("refreshToken", refresh), true);
    }

    void feedback(String token, String content) throws IOException {
        JSONObject body = fields("title", "Android TV", "content", content);
        try { body.put("type", 3); } catch (JSONException invalid) { throw new IOException(invalid); }
        request("POST", ROOT + "app/app-feedback-for-client", token, body, false);
    }

    static JSONObject fields(String... pairs) throws Failure {
        JSONObject data = new JSONObject();
        try {
            for (int i = 0; i < pairs.length; i += 2)
                if (pairs[i + 1] != null) data.put(pairs[i], pairs[i + 1]);
        } catch (JSONException invalid) {
            throw new Failure(false, true);
        }
        return data;
    }

    JSONObject request(String method, String path, String bearer, JSONObject body, boolean noContent)
            throws IOException {
        if (origin == null || !path.startsWith(ROOT) || path.contains("..")
                || bearer != null && !validToken(bearer))
            throw new Failure(false, false);
        HttpsURLConnection connection = factory.open(new URL(origin, path));
        try {
            if (configure != null) configure.configure(connection);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestProperty("X-CMS-Client", "wjys-app");
            connection.setUseCaches(false);
            connection.setConnectTimeout(5000);
            connection.setReadTimeout(5000);
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("Connection", "close");
            if (bearer != null) connection.setRequestProperty("Authorization", "Bearer " + bearer);
            connection.setRequestMethod(method);
            if (body != null || method.equals("POST")) {
                byte[] payload = body == null ? new byte[0] : body.toString().getBytes("UTF-8");
                connection.setFixedLengthStreamingMode(payload.length);
                connection.setDoOutput(true);
                if (body != null)
                    connection.setRequestProperty(
                            "Content-Type", "application/json; charset=utf-8");
                OutputStream output = connection.getOutputStream();
                try {
                    output.write(payload);
                } finally {
                    output.close();
                }
            }
            int status = connection.getResponseCode();
            if (status == 204 && noContent) return null;
            if (status == 401 || status == 403) throw new Failure(status == 401 && bearer != null || path.equals(PREFIX + "refresh-token"), true);
            if (status != 200) {
                throw new Failure(false, status >= 400 && status < 500 && status != 429);
            }
            InputStream input = connection.getInputStream();
            try {
                String raw = CmsNoticeClient.readBody(input);
                if (path.equals(PREFIX + "send-sms")) {
                    if (!"true".equals(raw.trim())) throw new Failure(false, true);
                    return new JSONObject();
                }
                if (path.equals(ROOT + "app/app-management/shortcuts"))
                    return CmsNoticeClient.parseObject("{\"items\":" + raw + "}");
                return CmsNoticeClient.parseObject(raw);
            } catch (JSONException invalid) {
                throw new Failure(false, false);
            } finally {
                input.close();
            }
        } finally {
            if (close == null) connection.disconnect();
            else close.close(connection);
        }
    }
}
