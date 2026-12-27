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
    static final String ROOT = CmsNoticeClient.ROOT;
    static final String CLIENT = CmsNoticeClient.CLIENT;
    private static final String PREFIX = ROOT + "member/member-auth/";
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9._~+/=-]{1,8192}");

    interface ConnectionFactory {
        HttpsURLConnection open(URL target) throws IOException;
    }

    public static final class Failure extends IOException {
        public final boolean expired;
        public final boolean rejected;
        /** 实际 HTTP 状态；本地响应格式错误为 0 */
        public final int status;

        Failure(boolean expired, boolean rejected) {
            this(expired, rejected, 0);
        }

        /** 保留 HTTP 状态供调用端区分临时服务故障与不可重试的业务拒绝 */
        Failure(boolean expired, boolean rejected, int status) {
            super("CMS account request failed");
            this.expired = expired;
            this.rejected = rejected;
            this.status = status;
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
            memberName = id;
            nickName = CmsNoticeClient.text(data, "nick");
            groupName = data.optBoolean("isMember") ? "会员" : "";
            portrait = CmsNoticeClient.text(data, "avatar");
            endTime = CmsNoticeClient.text(data, "memberExpireTime");
            email = CmsNoticeClient.text(data, "email");
            if (id.isEmpty()) throw new Failure(false, false);
        }
    }

    static final class Credentials {
        final String access;
        final String refresh;
        final String memberId;

        /** 产品网关返回令牌与会员编号；会员资料另外从已认证接口读取 */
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

    /** 只下载本产品同源的 Android 发行方案，不跟随重定向 */
    String fetchPublishedConfig(String url) throws IOException {
        URL target = new URL(url);
        String path = target.getPath();
        if (origin == null
                || !path.matches(ROOT + "cinema/tvbox/official/android-(mobile|lite)/config")
                || !url.equals(new URL(origin, path).toExternalForm()))
            throw new IOException("Invalid official content service address");
        HttpsURLConnection connection = factory.open(target);
        try {
            if (configure != null) configure.configure(connection);
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(5000);
            connection.setReadTimeout(5000);
            connection.setUseCaches(false);
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("X-CMS-Client", CLIENT);
            int maxBytes = 4 * 1024 * 1024;
            int status = connection.getResponseCode();
            if (status != 200)
                throw new Failure(false, status >= 400 && status < 500 && status != 429, status);
            if (connection.getContentLength() > maxBytes)
                throw new IOException("Official content service response unavailable");
            InputStream input = connection.getInputStream();
            try {
                return CmsNoticeClient.readBody(input, maxBytes);
            } finally {
                input.close();
            }
        } finally {
            if (close == null) connection.disconnect();
            else close.close(connection);
        }
    }

    /** 登录或注册时报告实际发行端及本机随机安装号 */
    Credentials authenticate(
            boolean register,
            String username,
            String password,
            String nickname,
            String deviceId,
            String deviceType)
            throws IOException {
        JSONObject body =
                fields(
                        "memberName",
                        username,
                        "password",
                        password,
                        "deviceId",
                        deviceId,
                        "deviceType",
                        deviceType,
                        "nickName",
                        register && !nickname.isEmpty() ? nickname : null);
        return new Credentials(
                request("POST", PREFIX + (register ? "register" : "login"), null, body, false));
    }

    /** 使用刷新令牌轮换会话，不将其放入 Bearer 请求头 */
    Credentials refresh(String token) throws IOException {
        return new Credentials(
                request(
                        "POST",
                        PREFIX + "refresh-token",
                        null,
                        fields("refreshToken", token),
                        false));
    }

    /** 匿名登记安装实例，不将访客响应作为用户登录或云片库授权 */
    void registerInstallation(String installationSecret, String deviceType) throws IOException {
        request(
                "POST",
                PREFIX + "device-register",
                null,
                fields("installationSecret", installationSecret, "deviceType", deviceType),
                false);
    }

    /** 由产品网关验证当前会员身份 */
    Profile profile(String token) throws IOException {
        return new Profile(request("GET", PREFIX + "info", token, null, false));
    }

    /** 撤销与本机访问令牌配对的刷新会话 */
    void logout(String token, String refresh) throws IOException {
        request("POST", PREFIX + "logout", token, fields("refreshToken", refresh), true);
    }

    /** 按用户指令撤销当前会员的全部会话 */
    void logoutAll(String token) throws IOException {
        request("POST", PREFIX + "logout-all", token, null, true);
    }

    /** 资料更新是全量更新，不能把未改动的字段省略或清空 */
    void updateProfile(String token, String name, String portrait, String email)
            throws IOException {
        request(
                "PUT",
                PREFIX + "profile",
                token,
                fields(
                        "nickName",
                        name,
                        "avatar",
                        portrait,
                        "email",
                        email.isEmpty() ? null : email),
                true);
    }

    /** 修改密码后服务端会注销已有刷新会话 */
    void changePassword(String token, String old, String changed) throws IOException {
        request(
                "POST",
                PREFIX + "change-password",
                token,
                fields("oldPassword", old, "newPassword", changed),
                true);
    }

    /** 产品反馈接口按标题、正文和枚举类型收件，不收集接口未支持的联系方式 */
    void feedback(String token, String title, String content) throws IOException {
        JSONObject body = fields("title", title.isEmpty() ? "客户端反馈" : title, "content", content);
        try {
            body.put("type", 3);
        } catch (JSONException invalid) {
            throw new Failure(false, true);
        }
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

    /** 只允许产品路径；网关使用 HTTP 状态及直接 DTO，不解析旧的 data 包装 */
    JSONObject request(
            String method, String path, String bearer, JSONObject body, boolean noContent)
            throws IOException {
        if (origin == null
                || !path.startsWith(ROOT)
                || path.contains("..")
                || bearer != null && !validToken(bearer)) throw new Failure(false, false);
        HttpsURLConnection connection = factory.open(new URL(origin, path));
        try {
            if (configure != null) configure.configure(connection);
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setConnectTimeout(5000);
            connection.setReadTimeout(5000);
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("X-CMS-Client", CLIENT);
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
            // 业务权限不足不意味着登录失效；只有刷新凭证被拒或认证过期才清理会话。
            if (status == 401 || status == 403)
                throw new Failure(
                        status == 401 && bearer != null || path.equals(PREFIX + "refresh-token"),
                        true, status);
            if (status != 200) {
                throw new Failure(false, status >= 400 && status < 500 && status != 429, status);
            }
            InputStream input = connection.getInputStream();
            try {
                return CmsNoticeClient.parseObject(CmsNoticeClient.readBody(input));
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

    static JSONObject requireObject(JSONObject outer, String key) throws Failure {
        JSONObject data = outer.optJSONObject(key);
        if (data == null) throw new Failure(false, false);
        return data;
    }
}
