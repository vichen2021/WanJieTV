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

        public final int httpStatus;

        Failure(boolean expired, boolean rejected) {
            this(expired, rejected, 0);
        }

        Failure(boolean expired, boolean rejected, int status) {
            super("CMS account request failed");
            this.httpStatus = status;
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
            memberName = id;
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

    private String installationId;

    /** 仅传随机安装编号，不读取硬件标识。 */
    public void setInstallationId(String id) {
        installationId = id;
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
        if (!path.matches(ROOT + "cinema/tvbox/(?:official/android-tv|[a-zA-Z0-9_-]{1,80})/config")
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

    Credentials authenticate(boolean register, String memberName, String password) throws IOException {
        return new Credentials(request("POST", PREFIX + (register ? "register" : "login"), null,
                fields("memberName", memberName, "password", password, "deviceId", installationId,
                        "deviceType", installationId == null ? null : "android-tv"), false));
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

    /** 普通反馈与脱敏诊断共用 CMS 会员反馈接口。 */
    void feedback(String token, int type, String title, String content) throws IOException {
        JSONObject body = fields("title", title, "content", content);
        try { body.put("type", type); } catch (JSONException invalid) { throw new IOException(invalid); }
        JSONObject result = request("POST", ROOT + "app/app-feedback-for-client", token, body, false);
        // 服务端返回已入库的反馈编号后，客户端才能将日志标记为已提交。
        if (result.optString("id").isEmpty()) throw new IOException("未收到反馈编号");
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

    /** 发送会员请求，在接口边界区分登录过期、权限拒绝与网络故障 */
    JSONObject request(String method, String path, String bearer, JSONObject body, boolean noContent)
            throws IOException {
        if (origin == null || !path.startsWith(ROOT) || path.contains("..")
                || bearer != null && !validToken(bearer))
            throw new Failure(false, false);
        // 带 switches 参数的真实广告配置和额度都是只读查询，仅这些请求允许自动重发。
        boolean playbackRead = "GET".equals(method) && (path.startsWith(ROOT + "app/ad/config?")
                || path.equals(ROOT + "member/rewarded-video/quota"));
        try {
            return requestOnce(method, path, bearer, body, noContent, playbackRead, 5000);
        } catch (IOException failure) {
            // 授权失败交给账号队列，服务端拒绝或格式错误不能按网络中断重试。
            if (!playbackRead || (failure instanceof Failure && ((Failure) failure).httpStatus < 500))
                throw failure;
            // 真机弱网下连续两次卡在 5 秒。仅超时后的只读重试延长连接窗口。
            int retryConnectMs = failure instanceof java.net.SocketTimeoutException ? 10000 : 5000;
            return requestOnce(method, path, bearer, body, noContent, true, retryConnectMs);
        }
    }

    /** 执行单次请求，按播放前检查、直看和扫码准备各自的等待时间读取响应 */
    private JSONObject requestOnce(String method, String path, String bearer, JSONObject body, boolean noContent,
                                   boolean playbackRead, int connectMs) throws IOException {
        HttpsURLConnection connection = factory.open(new URL(origin, path));
        try {
            if (configure != null) configure.configure(connection);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestProperty("X-CMS-Client", "wjys-app");
            connection.setUseCaches(false);
            // 连接超时后尽早换连接重试，已连接的播放前查询沿用广告请求的 15 秒读取上限。
            boolean direct = path.startsWith(ROOT + "member/rewarded-video/apex/");
            connection.setConnectTimeout(direct ? 15000 : connectMs);
            // 星汇不可用时服务端还需向 Rocom 取码，仅创建和取码延长等待，轮询和跳过不重发。
            String scans = ROOT + "member/rewarded-video/xinghui/sessions";
            boolean prepareScan = ("POST".equals(method) && path.equals(scans))
                    || ("GET".equals(method) && path.startsWith(scans + "/")
                        && (path.endsWith("/code") || path.endsWith("/code?preferQrLink=true")));
            connection.setReadTimeout(prepareScan ? 40000 : playbackRead || direct ? 15000 : 5000);
            connection.setRequestProperty("Accept", "application/json");
            if (!playbackRead && !direct && !path.equals(PREFIX + "refresh-token"))
                connection.setRequestProperty("Connection", "close");
            if (installationId != null && (path.startsWith(ROOT + "app/ad/config?") || path.equals(ROOT + "app/ad/event")))
                connection.setRequestProperty("X-TV-Installation", installationId);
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
            if (status == 401) throw new Failure(bearer != null || path.equals(PREFIX + "refresh-token"), true, status);
            if (status == 403) {
                // Member 的两类认证错误共用 403，只匹配对应接口的明确响应，普通权限拒绝不动账号。
                boolean refreshing = path.equals(PREFIX + "refresh-token");
                boolean expired = false;
                boolean rejected = false;
                if (refreshing || path.equals(PREFIX + "login")) {
                    InputStream error = connection.getErrorStream();
                    if (error != null) {
                        try {
                            JSONObject envelope = CmsNoticeClient.parseObject(CmsNoticeClient.readBody(error));
                            JSONObject detail = envelope.optJSONObject("error");
                            String message = detail == null ? "" : detail.optString("message");
                            expired = refreshing && ("RefreshToken 无效或已过期".equals(message)
                                    || "刷新令牌已使用、撤销或过期".equals(message));
                            // 首次注册请求可能未送达，只有待注册流程会用同一组本机凭据补注册。
                            rejected = !refreshing && "用户名或密码错误".equals(message);
                        } catch (JSONException invalid) {
                            // 非约定响应仍按权限拒绝处理，保留现有账号，避免误判为登录过期。
                        } finally {
                            error.close();
                        }
                    }
                }
                throw new Failure(expired, expired || rejected, status);
            }
            if (status != 200) {
                throw new Failure(false, status >= 400 && status < 500 && status != 429, status);
            }
            InputStream input = connection.getInputStream();
            try {
                String raw = CmsNoticeClient.readBody(input);
                if (path.equals(ROOT + "app/app-management/shortcuts")
                        || (path.startsWith(ROOT + "app/ad/config?") && raw.trim().startsWith("[")))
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
