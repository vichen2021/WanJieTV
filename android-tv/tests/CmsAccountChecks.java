package com.pilipala.wjcms;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.security.cert.Certificate;
import java.util.ArrayDeque;
import java.util.UUID;
import javax.net.ssl.HttpsURLConnection;
import org.json.JSONObject;

public final class CmsAccountChecks {
    public static void main(String[] args) throws Exception {
        final TestServer server = new TestServer();
        final MemoryStore store = new MemoryStore();
        final CmsAccountClient client =
                new CmsAccountClient("https://cms.example.test/", server, null, null);
        CmsAccountSession session = new CmsAccountSession(client, store, "android-tv");

        server.next("login", 200, success(tokens("one") + ",\"member\":" + profile()));
        check(
                session.authenticate(false, "tester", "Secret_8", "").memberName.equals("tester"),
                "login profile");
        check(
                store.refresh.equals("refresh.one") && !store.device.isEmpty(),
                "store refresh and device");
        JSONObject login = new JSONObject(server.last.request.toString("UTF-8"));
        check(
                login.getString("deviceId").equals(store.device)
                        && login.getString("deviceType").equals("android-tv"),
                "installation binding");
        check(
                login.getString("password").equals("Secret_8") && server.last.bearer == null,
                "login credentials sent only in request body");

        session = new CmsAccountSession(client, store, "android-tv");
        server.next("refresh", 200, success(tokens("two")));
        server.offline("profile");
        check(
                session.loadProfile() == null && session.hasSession(),
                "offline restore remains recoverable");
        check(store.refresh.equals("refresh.two"), "rotate before fetching profile");
        server.next("profile", 200, success(profile().substring(1, profile().length() - 1)));
        check(
                session.loadProfile().memberName.equals("tester"),
                "retry profile without reusing refresh");
        check("Bearer access.two".equals(server.last.bearer), "profile uses access credential");

        server.offline("logout");
        CmsAccountSession.LogoutResult localOnly = session.logout();
        check(
                localOnly.localErased
                        && !localOnly.serverConfirmed
                        && !session.hasSession()
                        && store.refresh.isEmpty(),
                "local logout survives failed server revoke");
        check("Bearer access.two".equals(server.last.bearer), "logout uses access credential");
        check(session.loadProfile() == null, "guest makes no network request");

        store.refresh = "refresh.invalid";
        session = new CmsAccountSession(client, store, "android-tv");
        server.next(
                "refresh", 200, "{\"statusCode\":403,\"succeeded\":false,\"errors\":\"无效的刷新令牌\"}");
        try {
            session.loadProfile();
            throw new AssertionError("revoked refresh accepted");
        } catch (CmsAccountClient.Failure expected) {
            check(expected.expired && store.refresh.isEmpty(), "invalid refresh cleared");
        }

        store.refresh = "refresh.offline";
        session = new CmsAccountSession(client, store, "android-tv");
        server.offline("refresh");
        check(
                session.loadProfile() == null && store.refresh.equals("refresh.offline"),
                "offline token retained");
        server.next("refresh", 302, "");
        check(
                session.loadProfile() == null && store.refresh.equals("refresh.offline"),
                "redirect not replayed");
        server.next("refresh", 200, "{\"statusCode\":403,\"succeeded\":false,\"errors\":\"维护中\"}");
        check(
                session.loadProfile() == null && store.refresh.equals("refresh.offline"),
                "unrelated rejection preserves refresh");
        server.next("refresh", 401, "");
        try {
            session.loadProfile();
            throw new AssertionError("HTTP 401 accepted");
        } catch (CmsAccountClient.Failure expected) {
            check(expected.expired && store.refresh.isEmpty(), "HTTP 401 clears validated session");
        }
        store.refresh = "refresh.forbidden";
        session = new CmsAccountSession(client, store, "android-tv");
        server.next("refresh", 403, "");
        try {
            session.loadProfile();
            throw new AssertionError("HTTP 403 accepted");
        } catch (CmsAccountClient.Failure expected) {
            check(
                    expected.expired && store.refresh.isEmpty(),
                    "HTTP 403 clears rejected credential");
        }

        session = new CmsAccountSession(client, new MemoryStore(), "android-tv");
        server.next("register", 200, success(tokens("new") + ",\"member\":" + profile()));
        session.authenticate(true, "tester", "Pass1234", "昵称");
        check(
                new JSONObject(server.last.request.toString("UTF-8"))
                        .getString("nickName")
                        .equals("昵称"),
                "registration sends optional nickname");
        server.next("logout", 204, "");
        check(confirmed(session.logout()), "empty HTTP 204 logout");
        check(server.replies.isEmpty(), "all expected requests completed");
        verifyColdLogout();
        verifyExpiredAccessLogout();
        verifyEraseFailure();
        verifyMemberActions();
        verifyAppServices();
        verifyLibrary();
        verifyRewards();
        System.out.println(
                "CMS account login, registration, rotation, retry, and logout checks passed");
        if (args.length == 1) verifyHttpsFixture(args[0]);
    }

    private static void verifyRewards() throws Exception {
        check("1天1小时1分钟".equals(RewardVideo.duration(1501)), "mixed duration");
        check("2天".equals(RewardVideo.duration(2880)), "whole days");
        check("30分钟".equals(RewardVideo.duration(30)), "minute duration");
        check(RewardVideo.https("http://example.test").isEmpty(), "reject cleartext");
        check(RewardVideo.https("https://user@example.test/").isEmpty(), "reject userinfo");
        check(RewardVideo.expiry("2026-11-29T08:00:00.1234567+08:00")
                == RewardVideo.expiry("2026-11-29T00:00:00Z")
                && RewardVideo.expiry("2026-11-29T00:00:00Z") > 0, "ISO expiry");
        String root = "/api/app/member/rewarded-video/";
        for (String platform : new String[]{"android-tv", "android-mobile"}) {
            TestServer server = new TestServer();
            CmsAccountSession session = new CmsAccountSession(
                    new CmsAccountClient("https://cms.example.test", server, null, null),
                    new MemoryStore(), platform);
            server.next("login", 200, success(tokens("reward") + ",\"member\":" + profile()));
            String member = session.authenticate(false, "tester", "Secret_8", "").id;
            RewardVideo api = new RewardVideo(session, member, platform);
            server.route("GET", root + "offer?platform=" + platform, 200,
                    success("\"available\":true,\"rewardMinutes\":120"));
            check(api.fetch("", false).getLong("rewardMinutes") == 120, "configured duration");
            String id = UUID.randomUUID().toString();
            server.route("POST", root + "sessions", 0, "");
            try { api.fetch(id, true); throw new AssertionError("unexpected create success"); }
            catch (SocketTimeoutException expected) {}
            String row = "\"requestId\":\"" + id + "\",\"status\":\"";
            server.route("POST", root + "sessions", 200, success(row + "pending\",\"rewardMinutes\":30"));
            JSONObject pending = api.fetch(id, true);
            check("30分钟".equals(RewardVideo.duration(pending.getLong("rewardMinutes"))),
                    "changed award comes from the created session");
            JSONObject post = new JSONObject(server.last.request.toString("UTF-8"));
            check(id.equals(post.getString("requestId")) && platform.equals(post.getString("platform"))
                    && "Bearer access.reward".equals(server.last.bearer), "idempotent authorized create");
            server.route("GET", root + "sessions/" + id, 200,
                    success(row + "completed\",\"rewardMinutes\":30"));
            JSONObject completed = api.fetch(id, false);
            check(completed.getString("status").equals("completed")
                    && completed.getLong("rewardMinutes") == 30, "granted snapshot");
            try {
                new RewardVideo(session, "another-member", platform).fetch(id, false);
                throw new AssertionError("cross-member request");
            } catch (IOException expected) {}
        }
    }

    private static void verifyColdLogout() throws Exception {
        TestServer server = new TestServer();
        MemoryStore store = new MemoryStore();
        store.refresh = "refresh.cold";
        CmsAccountSession session =
                new CmsAccountSession(
                        new CmsAccountClient("https://cms.example.test", server, null, null),
                        store,
                        "android-tv");
        server.offline("refresh");
        check(
                session.loadProfile() == null && session.hasSession(),
                "cold restore temporarily offline");
        server.onOpen =
                () ->
                        check(
                                store.refresh.isEmpty(),
                                "erase before network and never save rotated logout token");
        server.next("refresh", 200, success(tokens("logout")));
        server.next("logout", 204, "");
        check(
                confirmed(session.logout()) && server.replies.isEmpty(),
                "cold logout refreshes and revokes on server");
        check(
                "Bearer access.logout".equals(server.last.bearer),
                "revoke uses rotated access token");
        check(store.refresh.isEmpty() && !session.hasSession(), "cold logout erases credentials");
    }

    private static void verifyExpiredAccessLogout() throws Exception {
        TestServer server = new TestServer();
        MemoryStore store = new MemoryStore();
        CmsAccountSession session =
                new CmsAccountSession(
                        new CmsAccountClient("https://cms.example.test", server, null, null),
                        store,
                        "android-tv");
        server.next("login", 200, success(tokens("expired") + ",\"member\":" + profile()));
        session.authenticate(false, "tester", "Secret_8", "");
        server.next("logout", 401, "");
        server.next("refresh", 200, success(tokens("replacement")));
        server.next("logout", 204, "");
        check(
                confirmed(session.logout()) && server.replies.isEmpty(),
                "expired access logout refreshes once");
        check(
                "Bearer access.replacement".equals(server.last.bearer),
                "revoke uses replacement access token");
        check(
                store.refresh.isEmpty() && !session.hasSession(),
                "expired access logout clears credentials");
    }

    private static void verifyEraseFailure() throws Exception {
        TestServer server = new TestServer();
        MemoryStore store = new MemoryStore();
        store.refresh = "refresh.retained";
        store.eraseFails = true;
        CmsAccountSession session =
                new CmsAccountSession(
                        new CmsAccountClient("https://cms.example.test", server, null, null),
                        store,
                        "android-tv");
        server.next("refresh", 200, success(tokens("revoke")));
        server.next("logout", 204, "");
        CmsAccountSession.LogoutResult result = session.logout();
        check(
                !result.localErased && result.serverConfirmed,
                "distinguish erase failure from server revoke");
        check(
                !session.hasSession() && store.refresh.equals("refresh.retained"),
                "failed erase only clears memory");
        store.eraseFails = false;
        check(
                session.eraseSavedSession() && store.refresh.isEmpty() && server.replies.isEmpty(),
                "retry erase without repeating server logout");
    }

    private static boolean confirmed(CmsAccountSession.LogoutResult result) {
        return result.localErased && result.serverConfirmed;
    }

    private static void verifyMemberActions() throws Exception {
        TestServer server = new TestServer();
        MemoryStore store = new MemoryStore();
        CmsAccountSession session = new CmsAccountSession(
                new CmsAccountClient("https://cms.example.test", server, null, null), store,
                "android-tv");
        server.next("login", 200, success(tokens("member") + ",\"member\":" + profile()));
        session.authenticate(false, "tester", "Secret_8", "");
        server.route("GET", "/api/app/member/profile/profile", 200,
                success(profile().substring(1, profile().length() - 1)));
        check(session.loadMemberProfile().memberName.equals("tester"), "extended profile");
        server.route("PUT", "/api/app/member/profile/profile", 204, "");
        session.updateProfile("昵称", "", "tester@example.test");
        JSONObject updated = new JSONObject(server.last.request.toString("UTF-8"));
        check(updated.getString("nickName").equals("昵称") && updated.getString("portrait").isEmpty(), "profile fields");
        server.route("PUT", "/api/app/member/profile/password", 204, "");
        session.changePassword("Secret_8", "New_123", "New_123");
        check(new JSONObject(server.last.request.toString("UTF-8")).getString("confirmPassword").equals("New_123"),
                "password confirmation");
        server.route("POST", "/api/app/feedback", 204, "");
        session.feedback("播放", "需要更清晰的播放反馈内容", "");
        JSONObject feedback = new JSONObject(server.last.request.toString("UTF-8"));
        check(!feedback.has("images") && !feedback.has("contact"), "feedback optional fields");
        server.next("logout-all", 204, "");
        check(session.logoutAll() && store.refresh.isEmpty(), "logout all clears after confirmation");
        check(server.replies.isEmpty(), "expected routes consumed");
    }

    private static void verifyAppServices() throws Exception {
        TestServer server = new TestServer();
        CmsAppServices client = new CmsAppServices(new CmsAccountClient(
                "https://cms.example.test", server, null, null), "android-tv", 90);
        server.route("GET", "/api/app/config/init?platform=android-tv&versionCode=90&includeAds=false",
                200, success("\"navs\":[],\"contentService\":{\"code\":\"default\",\"configPath\":\"/api/app/tvbox/default/config\"}"));
        check(client.initialization().officialConfig.equals("https://cms.example.test/api/app/tvbox/default/config"),
                "official profile always uses configured origin");
        check(server.last.bearer == null, "bootstrap is anonymous");
        server.route("GET", "/api/app/nav/list", 200,
                "{\"statusCode\":200,\"succeeded\":true,\"data\":["
                + "{\"action\":0,\"code\":\"feedback\",\"url\":\"https://example.org\",\"name\":\"外部\"},"
                + "{\"action\":\"Page\",\"code\":\"feedback\",\"url\":\"/user/feedback\",\"name\":\"意见反馈\"}]}");
        java.util.List<CmsAppServices.Shortcut> nav = client.navigation();
        check(nav.size() == 1 && nav.get(0).destination == CmsAppServices.Destination.FEEDBACK,
                "navigation only activates an allowlisted route");
        server.route("GET", "/api/app/version/check?platform=android-tv&versionCode=90", 200,
                success("\"versionCode\":91,\"hasUpdate\":true,\"isForce\":true,\"versionName\":\"2.0\""));
        check(client.version().required, "version metadata reflects installed version");
    }

    private static void verifyLibrary() throws Exception {
        TestServer server = new TestServer();
        CmsAccountSession session = new CmsAccountSession(
                new CmsAccountClient("https://cms.example.test", server, null, null), new MemoryStore(),
                "android-tv");
        server.next("login", 200, success(tokens("library") + ",\"member\":" + profile()));
        session.authenticate(false, "tester", "Secret_8", "");
        CmsLibrary library = session.library();
        CmsLibrary.Item item = CmsLibrary.Item.of("test-source", "opaque + value");
        check(CmsLibrary.Item.of("a", "https://private.example/url") == null, "URLs aren't content IDs");
        String query = "?sourceKey=test-source&itemId=opaque+%2B+value";
        server.route("GET", "/api/app/member/favorite/check" + query, 200,
                "{\"statusCode\":200,\"succeeded\":true,\"data\":false}");
        check(!library.checked(item), "read favorite state");
        server.route("POST", "/api/app/member/favorite/toggle", 200, success("\"isFavorited\":true"));
        check(library.setFavorite(item, "样片", true), "explicit favorite write");
        check(new JSONObject(server.last.request.toString("UTF-8")).getBoolean("isFavorited"),
                "favorite writes desired state");
        String id = "439e07e4-6773-43cd-a685-8eaefb1703d5";
        String row = "{\"id\":\"" + id + "\",\"sourceKey\":\"test-source\",\"itemId\":\"opaque + value\","
                + "\"vodName\":\"样片\",\"fj\":\"第 1 集\",\"source\":\"线路 A\",\"seek\":40,\"total\":80}";
        server.route("GET", "/api/app/member/favorite/list?skipCount=0&maxResultCount=20", 200,
                success("\"totalCount\":1,\"items\":[" + row + "]"));
        check(library.list(false, 0).rows.size() == 1, "favorite list envelope");
        server.route("POST", "/api/app/member/history/record", 204, "");
        library.record(item, "样片", "第 1 集", "线路 A", 40_999, 80_000, "", 0);
        JSONObject record = new JSONObject(server.last.request.toString("UTF-8"));
        check(record.getInt("seek") == 40 && record.getInt("total") == 80
                        && record.getString("playedAt").equals("1970-01-01T00:00:00.000Z"),
                "history converts to seconds and sends original time");
        server.route("GET", "/api/app/member/history/last" + query, 200,
                "{\"statusCode\":200,\"succeeded\":true,\"data\":" + row + "}");
        check(library.last(item).seekSeconds == 40, "exact history lookup");
        server.route("GET", "/api/app/member/history/list?skipCount=20&maxResultCount=20", 200,
                success("\"totalCount\":21,\"items\":[" + row + "]"));
        check(!library.list(true, 20).more, "history pagination");
        server.route("DELETE", "/api/app/member/history", 204, "");
        library.deleteHistory(id);
        check(new JSONObject(server.last.request.toString("UTF-8")).getJSONArray("ids").getString(0).equals(id),
                "history uses a single array-shaped deletion request");
        server.route("DELETE", "/api/app/member/history/clear", 204, "");
        library.clearHistory();
        check(server.replies.isEmpty(), "all official library requests executed");
    }

    static void verifyHttpsFixture(String origin) throws Exception {
        CmsAccountClient client = new CmsAccountClient(origin, null, null);
        MemoryStore store = new MemoryStore();
        String username = "nd" + UUID.randomUUID().toString().substring(0, 9).replace("-", "");
        String password = "nD_" + UUID.randomUUID().toString().substring(0, 8);
        CmsAccountSession running = new CmsAccountSession(client, store, "android-tv");
        check(
                running.authenticate(true, username, password, "原生测试").memberName.equals(username),
                "HTTPS registration");
        client.registerInstallation(UUID.randomUUID().toString().replace("-", "")
                + UUID.randomUUID().toString().replace("-", ""), "android-tv");
        CmsAppServices publicApp = new CmsAppServices(client, "android-tv", 89);
        publicApp.initialization();
        publicApp.navigation();
        publicApp.version();
        running.updateProfile("真实接口测试", "", "native-fixture@example.test");
        check(running.loadMemberProfile().nickName.equals("真实接口测试"), "HTTPS profile update and reread");
        running.feedback("", "这是一条原生客户端接口联调反馈", "");
        CmsLibrary library = running.library();
        CmsLibrary.Item film = CmsLibrary.Item.of("native-fixture", "sample");
        check(!library.checked(film) && library.setFavorite(film, "接口测试片", true),
                "HTTPS favorite check and set");
        check(library.list(false, 0).rows.size() == 1 && !library.setFavorite(film, "接口测试片", false),
                "HTTPS favorite list and removal");
        library.record(film, "接口测试片", "第 1 集", "测试线路", 12000, 81000, "",
                System.currentTimeMillis());
        CmsLibrary.Row history = library.last(film);
        check(history != null && history.seekSeconds == 12 && library.list(true, 0).rows.size() == 1,
                "HTTPS history record, last, and list");
        library.deleteHistory(history.recordId);
        library.clearHistory();
        check(library.list(true, 0).rows.isEmpty(), "HTTPS history deletion and clear");
        String changedPassword = "new_" + password;
        running.changePassword(password, changedPassword, changedPassword);
        password = changedPassword;
        check(running.logoutAll(), "HTTPS logout all");
        check(
                running.authenticate(false, username, password, "").memberName.equals(username),
                "HTTPS login");
        String original = store.refresh;
        CmsAccountSession reopened = new CmsAccountSession(client, store, "android-tv");
        CmsAccountClient.Profile profile = reopened.loadProfile();
        check(
                profile != null
                        && profile.memberName.equals(username)
                        && !store.refresh.equals(original),
                "HTTPS refresh rotation and profile");
        String revoked = store.refresh;
        check(confirmed(reopened.logout()), "HTTPS final logout");
        store.refresh = revoked;
        try {
            new CmsAccountSession(client, store, "android-tv").loadProfile();
            throw new AssertionError("HTTPS revoked refresh was not classified as terminal");
        } catch (CmsAccountClient.Failure expired) {
            check(
                    expired.expired && store.refresh.isEmpty(),
                    "HTTPS revocation clears refresh storage");
        }
        System.out.println("CMS account HTTPS fixture passed");
    }

    static String tokens(String suffix) {
        return "\"accessToken\":\"access."
                + suffix
                + "\",\"refreshToken\":\"refresh."
                + suffix
                + "\",\"expiresIn\":900";
    }

    static String profile() {
        return "{\"id\":\"439e07e4-6773-43cd-a685-8eaefb1703d5\",\"memberName\":\"tester\",\"groupName\":\"默认会员\"}";
    }

    static String success(String fields) {
        return "{\"statusCode\":200,\"succeeded\":true,\"errors\":null,\"data\":{" + fields + "}}";
    }

    static void check(boolean pass, String message) {
        if (!pass) throw new AssertionError(message);
    }

    static final class MemoryStore implements CmsAccountSession.Store {
        String refresh = "";
        String device = "";
        boolean eraseFails;

        @Override
        public String read(String name) {
            return name.equals("refresh") ? refresh : device;
        }

        @Override
        public boolean write(String name, String value) {
            if (name.equals("refresh")) {
                if (eraseFails && value.isEmpty()) return false;
                refresh = value;
            } else device = value;
            return true;
        }
    }

    static final class TestServer implements CmsAccountClient.ConnectionFactory {
        final ArrayDeque<Object[]> replies = new ArrayDeque<>();
        FakeConnection last;
        Runnable onOpen;

        void next(String endpoint, int status, String body) {
            route(endpoint.equals("profile") ? "GET" : "POST", "/api/app/member/auth/" + endpoint, status, body);
        }

        void route(String method, String path, int status, String body) {
            replies.addLast(new Object[] {path, status, body, method});
        }

        void offline(String endpoint) {
            next(endpoint, 0, "");
        }

        @Override
        public HttpsURLConnection open(URL url) throws IOException {
            if (onOpen != null) onOpen.run();
            Object[] entry = replies.removeFirst();
            check(
                    url.toString()
                            .equals("https://cms.example.test" + entry[0]),
                    "request endpoint order and origin");
            last = new FakeConnection(url, (int) entry[1], (String) entry[2], (String) entry[3]);
            return last;
        }
    }

    static final class FakeConnection extends HttpsURLConnection {
        final int status;
        final byte[] payload;
        final ByteArrayOutputStream request = new ByteArrayOutputStream();
        String bearer;
        final String method;

        FakeConnection(URL url, int status, String payload, String method) throws IOException {
            super(url);
            this.status = status;
            this.payload = payload.getBytes("UTF-8");
            this.method = method;
        }

        @Override
        public int getResponseCode() throws IOException {
            check(!getInstanceFollowRedirects(), "redirects off");
            check(
                    getRequestMethod()
                            .equals(method),
                    "HTTP method");
            bearer = getRequestProperty("Authorization");
            if (status == 0) throw new SocketTimeoutException();
            return status;
        }

        @Override
        public OutputStream getOutputStream() {
            return request;
        }

        @Override
        public InputStream getInputStream() {
            return new ByteArrayInputStream(payload);
        }

        @Override
        public InputStream getErrorStream() {
            return new ByteArrayInputStream(payload);
        }

        @Override
        public void connect() {}

        @Override
        public void disconnect() {}

        @Override
        public boolean usingProxy() {
            return false;
        }

        @Override
        public String getCipherSuite() {
            return null;
        }

        @Override
        public Certificate[] getLocalCertificates() {
            return null;
        }

        @Override
        public Certificate[] getServerCertificates() {
            return null;
        }
    }
}
