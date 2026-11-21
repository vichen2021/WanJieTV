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
        CmsAccountSession session = new CmsAccountSession(client, store, "android-mobile");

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
                        && login.getString("deviceType").equals("android-mobile"),
                "installation binding");
        check(
                login.getString("password").equals("Secret_8") && server.last.bearer == null,
                "login credentials sent only in request body");

        session = new CmsAccountSession(client, store, "android-mobile");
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
        session = new CmsAccountSession(client, store, "android-mobile");
        server.next(
                "refresh", 200, "{\"statusCode\":403,\"succeeded\":false,\"errors\":\"无效的刷新令牌\"}");
        try {
            session.loadProfile();
            throw new AssertionError("revoked refresh accepted");
        } catch (CmsAccountClient.Failure expected) {
            check(expected.expired && store.refresh.isEmpty(), "invalid refresh cleared");
        }

        store.refresh = "refresh.offline";
        session = new CmsAccountSession(client, store, "android-mobile");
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
        session = new CmsAccountSession(client, store, "android-mobile");
        server.next("refresh", 403, "");
        try {
            session.loadProfile();
            throw new AssertionError("HTTP 403 accepted");
        } catch (CmsAccountClient.Failure expected) {
            check(
                    expected.expired && store.refresh.isEmpty(),
                    "HTTP 403 clears rejected credential");
        }

        session = new CmsAccountSession(client, new MemoryStore(), "android-mobile");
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
        System.out.println(
                "CMS account login, registration, rotation, retry, and logout checks passed");
        if (args.length == 1) verifyHttpsFixture(args[0]);
    }

    private static void verifyColdLogout() throws Exception {
        TestServer server = new TestServer();
        MemoryStore store = new MemoryStore();
        store.refresh = "refresh.cold";
        CmsAccountSession session =
                new CmsAccountSession(
                        new CmsAccountClient("https://cms.example.test", server, null, null),
                        store,
                        "android-mobile");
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
                        "android-mobile");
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
                        "android-mobile");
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

    static void verifyHttpsFixture(String origin) throws Exception {
        CmsAccountClient client = new CmsAccountClient(origin, null, null);
        MemoryStore store = new MemoryStore();
        String username = "nd" + UUID.randomUUID().toString().substring(0, 9).replace("-", "");
        String password = "nD_" + UUID.randomUUID().toString().substring(0, 8);
        CmsAccountSession running = new CmsAccountSession(client, store, "android-mobile");
        check(
                running.authenticate(true, username, password, "原生测试").memberName.equals(username),
                "HTTPS registration");
        check(confirmed(running.logout()), "HTTPS first logout");
        check(
                running.authenticate(false, username, password, "").memberName.equals(username),
                "HTTPS login");
        String original = store.refresh;
        CmsAccountSession reopened = new CmsAccountSession(client, store, "android-mobile");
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
            new CmsAccountSession(client, store, "android-mobile").loadProfile();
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
            replies.addLast(new Object[] {endpoint, status, body});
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
                            .equals("https://cms.example.test/api/app/member/auth/" + entry[0]),
                    "request endpoint order and origin");
            last = new FakeConnection(url, (int) entry[1], (String) entry[2]);
            return last;
        }
    }

    static final class FakeConnection extends HttpsURLConnection {
        final int status;
        final byte[] payload;
        final ByteArrayOutputStream request = new ByteArrayOutputStream();
        String bearer;

        FakeConnection(URL url, int status, String payload) throws IOException {
            super(url);
            this.status = status;
            this.payload = payload.getBytes("UTF-8");
        }

        @Override
        public int getResponseCode() throws IOException {
            check(!getInstanceFollowRedirects(), "redirects off");
            check(
                    getRequestMethod()
                            .equals(getURL().getPath().endsWith("profile") ? "GET" : "POST"),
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
