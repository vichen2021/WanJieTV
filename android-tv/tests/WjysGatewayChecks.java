package com.pilipala.wjcms;

import java.io.InputStream;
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
        store.setup = ""; // Simulate an older installation with a saved refresh token only.
        CmsAccountSession upgraded = new CmsAccountSession(client, store, "android-tv");
        check(id.equals(upgraded.restoreOrRegister().id) && "complete".equals(store.setup), "preserve existing member");
        check(upgraded.logout().localErased, "clear local session");
        check(new CmsAccountSession(client, store, "android-tv").restoreOrRegister() == null, "stay signed out");
    }

    public static void main(String[] args) throws Exception {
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
        String revoked = store.refresh;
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
