package com.pilipala.wjcms;

import java.io.InputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import javax.net.ssl.HttpsURLConnection;
import org.json.JSONObject;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import com.pilipala.marcomovie.Cms;

/** Only the ephemeral certificate for the test gateway is trusted, with normal hostname checks. */
public final class WjysGatewayChecks {
    private static final class Memory implements CmsAccountSession.Store {
        String refresh = "";
        String setup = "";
        public String read(String key) { return "refresh".equals(key) ? refresh : setup; }
        public boolean write(String key, String value) {
            if ("tv_account_setup".equals(key)) { setup = value; return true; }
            check("refresh".equals(key), "storage key");
            refresh = value;
            return true;
        }
    }

    static void check(boolean ok, String name) {
        if (!ok) throw new AssertionError(name);
    }

    static void checkAccountSetup(CmsAccountClient client) throws Exception {
        Memory store = new Memory();
        CmsAccountSession session = new CmsAccountSession(client, store, "android-tv");
        String id = session.restoreOrRegister().id;
        check(session.hasSession() && "complete".equals(store.setup), "first launch setup");
        store.refresh = new JSONObject(store.refresh).getString("refresh");
        store.setup = ""; // Simulate an older installation with a saved refresh token only.
        CmsAccountSession upgraded = new CmsAccountSession(client, store, "android-tv");
        check(id.equals(upgraded.restoreOrRegister().id) && "complete".equals(store.setup), "preserve existing member");
        check(upgraded.logout().localErased, "clear local session");
        check(new CmsAccountSession(client, store, "android-tv").restoreOrRegister() == null, "stay signed out");
    }

    static final class Gateway implements CmsAccountClient.ConnectionFactory {
        int registrations, logins, sequence, refreshStatus = 401;
        String owner = "42", generated;
        public HttpsURLConnection open(java.net.URL target) {
            return new HttpsURLConnection(target) {
                final ByteArrayOutputStream body = new ByteArrayOutputStream();
                final String path = target.getPath();
                public java.io.OutputStream getOutputStream() { return body; }
                public int getResponseCode() throws java.io.IOException {
                    if (path.endsWith("/refresh-token")) {
                        if (refreshStatus == 0) throw new java.net.SocketTimeoutException();
                        return refreshStatus;
                    }
                    if (path.endsWith("/register")) {
                        registrations++;
                        generated = body.toString("UTF-8");
                    } else if (path.endsWith("/login")) {
                        logins++;
                        if (owner.equals("42")) check(generated.equals(body.toString("UTF-8")), "same credentials");
                    }
                    return 200;
                }
                public InputStream getInputStream() {
                    JSONObject data = path.endsWith("/info") ? new JSONObject().put("id", owner).put("nick", "电视")
                            : new JSONObject().put("memberId", owner).put("token", "access").put("refreshToken", "r" + ++sequence);
                    return new ByteArrayInputStream(data.toString().getBytes(StandardCharsets.UTF_8));
                }
                public void connect() {}
                public void disconnect() {}
                public boolean usingProxy() { return false; }
                public String getCipherSuite() { return null; }
                public java.security.cert.Certificate[] getLocalCertificates() { return null; }
                public java.security.cert.Certificate[] getServerCertificates() { return null; }
            };
        }
    }

    static void offline() throws Exception {
        Gateway gateway = new Gateway();
        CmsAccountClient client = new CmsAccountClient("https://127.0.0.1:18474", gateway, null, null);
        Memory store = new Memory();
        CmsAccountSession first = new CmsAccountSession(client, store, "tv");
        first.start(true);
        check(store.setup.isEmpty(), "private startup");
        first.restoreOrRegister();
        for (int status : new int[]{0, 403, 503}) {
            gateway.refreshStatus = status;
            CmsAccountSession cold = new CmsAccountSession(client, store, "tv");
            check(cold.restoreOrRegister() == null && cold.verifiedMemberId().isEmpty(), "unverified");
            check("电视".equals(cold.displayProfile().nickName) && gateway.logins == 0, "display only");
        }
        gateway.refreshStatus = 401;
        CmsAccountSession restored = new CmsAccountSession(client, store, "tv");
        check("42".equals(restored.restoreOrRegister().id) && gateway.logins == 1, "automatic recovery");
        Memory copy = new Memory();
        copy.refresh = store.refresh;
        copy.setup = store.setup;
        gateway.owner = "99";
        CmsAccountSession mismatch = new CmsAccountSession(client, copy, "tv");
        try { mismatch.restoreOrRegister(); throw new AssertionError("wrong owner accepted"); }
        catch (CmsAccountClient.Failure expected) { check(!mismatch.hasSession(), "reject wrong owner"); }
        restored.authenticate(false, "manual", "manual-secret");
        check(!store.refresh.contains("manual-secret") && new JSONObject(store.refresh).getString("generated").isEmpty(), "manual");
        int before = gateway.logins;
        CmsAccountSession manual = new CmsAccountSession(client, store, "tv");
        try { manual.restoreOrRegister(); throw new AssertionError("expired manual session"); }
        catch (CmsAccountClient.Failure expected) { check(gateway.logins == before, "no fallback"); }
        check(manual.restoreOrRegister() == null && gateway.registrations == 1, "no replacement");
        gateway.refreshStatus = 200;
        checkAccountSetup(client);
        System.out.println("PASS offline TV session, recovery, identity, manual login, migration and logout");
    }

    public static void main(String[] args) throws Exception {
        if ("--offline".equals(args[0])) { offline(); return; }
        String origin = "https://127.0.0.1:" + Integer.parseInt(args[0]);
        KeyStore trusted = KeyStore.getInstance(KeyStore.getDefaultType());
        trusted.load(null);
        try (InputStream stream = Files.newInputStream(Path.of("tv.cer"))) {
            trusted.setCertificateEntry("gateway", CertificateFactory.getInstance("X.509").generateCertificate(stream));
        }
        TrustManagerFactory tm = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tm.init(trusted);
        SSLContext ssl = SSLContext.getInstance("TLS");
        ssl.init(null, tm.getTrustManagers(), null);
        CmsAccountClient client = new CmsAccountClient(origin, connection -> {
            check(connection.getURL().toString().startsWith(origin + CmsAccountClient.ROOT), "unexpected host");
            connection.setSSLSocketFactory(ssl.getSocketFactory());
        }, null);
        checkAccountSetup(client);
        CmsAppServices app = new CmsAppServices(client, "android-tv", 1);
        String config = app.initialization().officialConfig;
        Cms.Site site = Cms.parseConfig(client.fetchPublishedConfig(config), config).sites.get(0);
        String api = site.api;
        String key = site.siteId();
        Cms.Video video = Cms.listing(client.request("GET", CmsAccountClient.ROOT + "cinema/tvbox/vod", null, null, false)
                .toString()).videos.get(0);
        String vod = video.id;
        check(!video.lines.isEmpty() && !video.lines.get(0).episodes.isEmpty(), "playback lines");
        CmsLibrary.Item item = app.officialItem(config, key, api, vod);
        check(item != null && app.officialItem(config, "external", api, vod) == null
                && app.officialItem(config, key, api, "1234") == null
                && app.officialItem(config, key, api + "?external=1", vod) == null
                && app.officialItem("https://foreign.invalid", key, api, vod) == null, "catalog provenance");
        app.navigation();
        Memory store = new Memory();
        CmsAccountSession session = new CmsAccountSession(client, store, "android-tv");
        check(!session.hasSession(), "anonymous");
        String name = "tv" + java.util.UUID.randomUUID().toString().substring(0, 8);
        String password = java.util.UUID.randomUUID().toString();
        String id = session.authenticate(true, name, password).id;
        check(session.logout().serverConfirmed && store.refresh.isEmpty(), "registration logout");
        check(id.equals(session.authenticate(false, name, password).id), "password login");
        check(!id.isEmpty() && id.equals(session.loadProfile().id), "profile");
        session.feedback("TV smoke feedback");
        new CmsNoticeClient(origin).fetch(session);
        CmsLibrary library = session.library();
        check(!library.checked(item) && library.last(item) == null, "empty library");
        check(library.setFavorite(item, "Film", true) && library.checked(item), "favorite");
        check(library.list(false, 0).rows.get(0).item.id.equals(vod), "favorite list");
        library.record(item, "Film", "2", "1", 38000, 90000, "Episode 2", 40000);
        String initial = store.refresh;
        CmsAccountSession reopened = new CmsAccountSession(client, store, "android-tv");
        check(id.equals(reopened.loadProfile().id) && !store.refresh.equals(initial), "session rotation");
        library = reopened.library();
        CmsLibrary.Row record = library.last(item);
        check(record.seekSeconds == 38 && record.totalSeconds == 90 && record.episode.equals("2"), "resume");
        library.deleteHistory(library.list(true, 0).rows.get(0).recordId);
        library.clearHistory();
        check(library.last(item) == null && !library.setFavorite(item, "Film", false), "remove");
        String revoked = new JSONObject(store.refresh).getString("refresh");
        CmsAccountSession.LogoutResult result = reopened.logout();
        check(result.localErased && result.serverConfirmed && store.refresh.isEmpty(), "logout");
        try {
            client.refresh(revoked);
            throw new AssertionError("revoked token accepted");
        } catch (CmsAccountClient.Failure expected) {
            check(expected.expired, "refresh rejection");
        }
        System.out.println("PASS Android TV JVM HTTPS configuration, VOD, source isolation, registration, password login, feedback, notices, favorite, resume, rotation and logout");
    }
}
