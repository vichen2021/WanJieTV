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
    private static final String PREFIX = "/api/app/member/auth/";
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

        Profile(JSONObject data) throws Failure {
            id = CmsNoticeClient.text(data, "id");
            memberName = CmsNoticeClient.text(data, "memberName");
            nickName = CmsNoticeClient.text(data, "nickName");
            groupName = CmsNoticeClient.text(data, "groupName");
            if (id.isEmpty() || memberName.isEmpty()) throw new Failure(false, false);
        }
    }

    static final class Credentials {
        final String access;
        final String refresh;
        final long expiresIn;
        final Profile profile;

        Credentials(JSONObject data, boolean includesProfile) throws Failure {
            access = CmsNoticeClient.text(data, "accessToken");
            refresh = CmsNoticeClient.text(data, "refreshToken");
            Object expiry = data.opt("expiresIn");
            expiresIn = expiry instanceof Number ? ((Number) expiry).longValue() : 0;
            if (!validToken(access) || !validToken(refresh) || expiresIn <= 0)
                throw new Failure(false, false);
            profile = includesProfile ? new Profile(requireObject(data, "member")) : null;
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

    Credentials authenticate(
            boolean register,
            String username,
            String password,
            String nickname,
            String deviceId,
            String deviceType)
            throws IOException {
        JSONObject body = new JSONObject();
        try {
            body.put("memberName", username);
            body.put("password", password);
            body.put("deviceId", deviceId);
            body.put("deviceType", deviceType);
            if (register && !nickname.isEmpty()) body.put("nickName", nickname);
        } catch (JSONException invalid) {
            throw new Failure(false, true);
        }
        return new Credentials(
                requireObject(request(register ? "register" : "login", null, body), "data"), true);
    }

    Credentials refresh(String token) throws IOException {
        return new Credentials(requireObject(request("refresh", token, null), "data"), false);
    }

    Profile profile(String token) throws IOException {
        return new Profile(requireObject(request("profile", token, null), "data"));
    }

    void logout(String token) throws IOException {
        request("logout", token, null);
    }

    private JSONObject request(String action, String bearer, JSONObject body) throws IOException {
        if (origin == null || bearer != null && !validToken(bearer))
            throw new Failure(false, false);
        HttpsURLConnection connection = factory.open(new URL(origin, PREFIX + action));
        try {
            if (configure != null) configure.configure(connection);
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setConnectTimeout(5000);
            connection.setReadTimeout(5000);
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("Connection", "close");
            if (bearer != null) connection.setRequestProperty("Authorization", "Bearer " + bearer);
            if (action.equals("profile")) connection.setRequestMethod("GET");
            else {
                connection.setRequestMethod("POST");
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
            if (status == 204 && action.equals("logout")) return null;
            if (status == 401 || status == 403) throw new Failure(bearer != null, true);
            if (status != 200) {
                throw new Failure(false, status >= 400 && status < 500 && status != 429);
            }
            InputStream input = connection.getInputStream();
            JSONObject envelope;
            try {
                envelope = CmsNoticeClient.parseObject(CmsNoticeClient.readBody(input));
            } catch (JSONException invalid) {
                throw new Failure(false, false);
            } finally {
                input.close();
            }
            if (CmsNoticeClient.succeeded(envelope)) return envelope;
            int businessStatus = envelope.optInt("statusCode", 0);
            boolean expired =
                    bearer != null
                            && (businessStatus == 401
                                    || action.equals("refresh") && legacyExpiredRefresh(envelope));
            boolean rejected =
                    businessStatus == 403
                            || businessStatus == 400
                            || businessStatus == 401
                            || businessStatus == 409;
            throw new Failure(expired, rejected);
        } finally {
            if (close == null) connection.disconnect();
            else close.close(connection);
        }
    }

    private static boolean legacyExpiredRefresh(JSONObject envelope) {
        if (envelope.optInt("statusCode", 0) != 403) return false;
        String errors = CmsNoticeClient.text(envelope, "errors");
        return errors.equals("无效的刷新令牌") || errors.equals("会员不存在") || errors.equals("会员已被禁用");
    }

    private static JSONObject requireObject(JSONObject outer, String key) throws Failure {
        JSONObject data = outer.optJSONObject(key);
        if (data == null) throw new Failure(false, false);
        return data;
    }
}
