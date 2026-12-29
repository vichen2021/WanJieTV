package com.pilipala.wjcms;

import java.io.InputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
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
        String pending = "";
        public String read(String key) {
            if ("tv_pending_reward".equals(key)) return pending;
            return "refresh".equals(key) ? refresh : setup;
        }
        public boolean write(String key, String value) {
            if ("tv_page_ads".equals(key)) return true;
            if ("tv_pending_reward".equals(key)) { pending = value; return true; }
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
        String versionQuery = "platform=android-tv&versionCode=1&tvSdk=23&tvVariant=scan&downloadProtocol=1";
        org.json.JSONArray ads = new org.json.JSONArray();
        final CompletableFuture<JSONObject> diagnostic = new CompletableFuture<>();
        final java.util.concurrent.BlockingQueue<String> confirmations = new java.util.concurrent.LinkedBlockingQueue<>();
        final CompletableFuture<Void> refreshed = new CompletableFuture<>();
        String confirmation = "pending";
        String adRequest;
        int registrations, logins, sequence, refreshStatus = 401, readTimeout;
        String owner = "42", generated;
        public HttpsURLConnection open(java.net.URL target) {
            return new HttpsURLConnection(target) {
                final ByteArrayOutputStream body = new ByteArrayOutputStream();
                final String path = target.getPath();
                public java.io.OutputStream getOutputStream() { return body; }
                /** 记录真实客户端为当前请求设置的读取时限并返回测试回执 */
                public int getResponseCode() throws java.io.IOException {
                    Gateway.this.readTimeout = getReadTimeout();
                    if (path.endsWith("/app/ad/event")) {
                        check(getRequestProperty("Authorization") == null, "anonymous diagnostic");
                        JSONObject event = new JSONObject(body.toString("UTF-8"));
                        if ("NoFill".equals(event.optString("reason"))) diagnostic.complete(event);
                        return 204;
                    }
                    if (path.contains("/rewarded-video/apex/")) {
                        check("Bearer access".equals(getRequestProperty("Authorization")), "member-only reward");
                        adRequest = body.toString("UTF-8");
                        if (path.endsWith("/confirm")) confirmations.add(adRequest);
                    }
                    if (path.endsWith("/info") && "completed".equals(confirmation)) refreshed.complete(null);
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
                    if (path.endsWith("/ad/config")) {
                        check("platform=android-tv&switches=true".equals(target.getQuery()), "TV ad scope");
                        return new ByteArrayInputStream(new JSONObject().put("items", ads)
                                .toString().getBytes(StandardCharsets.UTF_8));
                    }
                    if (path.contains("/rewarded-video/apex/")) {
                        JSONObject response = new JSONObject().put("userId", "a".repeat(32)).put("status", confirmation).put("rewardMinutes", 15);
                        return new ByteArrayInputStream(response.toString().getBytes(StandardCharsets.UTF_8));
                    }
                    JSONObject data = path.endsWith("/info") ? new JSONObject().put("id", owner).put("nick", "电视")
                            : new JSONObject().put("memberId", owner).put("token", "access").put("refreshToken", "r" + ++sequence);
                    if (path.endsWith("/app/config/init")) {
                        check(target.getQuery().equals(versionQuery + "&includeAds=false"), "TV startup");
                        data = new JSONObject().put("contentService", new JSONObject().put("configPath",
                                CmsAccountClient.ROOT + "cinema/tvbox/official/android-tv/config"))
                                .put("version", new JSONObject().put("versionCode", 2).put("hasUpdate", true)
                                        .put("isForce", true).put("downloadUrl", "https://127.0.0.1:18474/tv.apk"))
                                .put("notices", new org.json.JSONArray()
                                        .put(new JSONObject().put("id", "1").put("title", "重要").put("isForce", true))
                                        .put(new JSONObject().put("id", "1").put("title", "重复").put("isTop", true))
                                        .put(new JSONObject().put("id", "2").put("title", "普通"))
                                        .put(new JSONObject().put("id", "3").put("title", "置顶").put("isTop", true).put("intro", "摘要")));
                    } else if (path.endsWith("/app/version/check")) {
                        check(target.getQuery().equals(versionQuery), "TV version");
                        data = new JSONObject().put("hasUpdate", true).put("versionCode", 2).put("isForce", true)
                                .put("browserDownloadUrl", "https://external.invalid/download");
                    }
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

    /** 以 TV 的实际网络代码核对 CMS 下发、匿名上报和会员验奖。 */
    static void checkAds() throws Exception {
        Gateway gateway = new Gateway();
        CmsAccountClient client = new CmsAccountClient("https://127.0.0.1:18474", gateway, null, null);
        CmsAccountSession guest = new CmsAccountSession(client, new Memory(), "android-tv");
        check(TvAdSlot.fetch(guest, 0, true) == null, "no fallback");
        for (int i = 1; i <= 5; i++) gateway.ads.put(new JSONObject().put("provider", "ApexAdx").put("initId", "1234")
                .put("slotId", java.util.UUID.randomUUID().toString()).put("placementId", "00" + i).put("adType", i));
        int[] order = {4, 5, 3, 2, 1};
        for (int i = 0; i < order.length; i++) check(TvAdSlot.fetch(guest, i, true).placementId.equals("00" + order[i]), "placement");
        TvAdSlot slot = TvAdSlot.fetch(guest, 0, true);
        slot.startTracking(guest, "Preview");
        slot.report("Load", "NoFill", "9902");
        // 等到匿名事件上报完成后再登录，保持两次会话的断言相互独立。
        JSONObject event = gateway.diagnostic.get(3, TimeUnit.SECONDS);
        check(event.getString("slotId").equals(slot.slotId) && event.getString("requestId").equals(slot.requestId),
                "diagnostic slot and request");
        Memory storage = new Memory();
        CmsAccountSession session = new CmsAccountSession(client, storage, "android-tv");
        session.restoreOrRegister();
        // 只有扫码创建和取码涉及服务端渠道回退，轮询、月跳过与直看保持原时限。
        String scan = "xinghui/sessions";
        session.rewardRequest("POST", scan, new JSONObject());
        check(gateway.readTimeout == 40000, "扫码创建读取时限");
        session.rewardRequest("GET", scan + "/test/code", null);
        check(gateway.readTimeout == 40000, "小程序码读取时限");
        session.rewardRequest("GET", scan + "/test/code?preferQrLink=true", null);
        check(gateway.readTimeout == 40000, "优先链接时兼容旧服务取图时限");
        session.rewardRequest("GET", scan + "/test", null);
        check(gateway.readTimeout == 5000, "扫码状态读取时限");
        session.rewardRequest("POST", "sessions/test/skip", new JSONObject());
        check(gateway.readTimeout == 5000, "月跳过读取时限");
        check(slot.begin(session).equals("a".repeat(32)), "session user");
        check(gateway.readTimeout == 15000, "直看创建读取时限");
        String request = new JSONObject(gateway.adRequest).getString("requestId");
        check(session.confirmApex(request, "order") == 0, "pending");
        gateway.confirmations.clear();
        // 先返回待验奖，再让同一交易在后台补查到账。用账号队列屏障避免测试与网络回包竞争。
        long deadline = System.currentTimeMillis() + 60000;
        session.confirmPlaybackReward("other", request, "other", deadline);
        session.confirmPlaybackReward("42", request, "expired", 1);
        session.confirmPlaybackReward("42", request, "order", deadline);
        CompletableFuture<Void> first = new CompletableFuture<>();
        CmsAccountSession.enqueue(() -> first.complete(null));
        first.get(3, TimeUnit.SECONDS);
        JSONObject sent = new JSONObject(gateway.confirmations.remove());
        check(request.equals(sent.getString("requestId")) && "order".equals(sent.getString("transId")), "original reward");
        check(gateway.confirmations.isEmpty() && !storage.pending.isEmpty() && !gateway.refreshed.isDone(), "pending without grant");
        CmsAccountSession.enqueue(() -> gateway.confirmation = "completed");
        String retry = gateway.confirmations.poll(4, TimeUnit.SECONDS);
        check(retry != null && sent.similar(new JSONObject(retry)), "retry same reward");
        gateway.refreshed.get(3, TimeUnit.SECONDS);
        check(storage.pending.isEmpty(), "granted and refreshed after ad page exit");
        // 模拟进程在交回播放任务后中断，重启恢复账号后只补交原始交易。
        storage.pending = new JSONObject(sent.toString()).put("owner", "42").put("expiresAt", deadline).toString();
        gateway.refreshStatus = 200;
        CmsAccountSession restarted = new CmsAccountSession(client, storage, "android-tv");
        restarted.start(false);
        String restored = gateway.confirmations.poll(3, TimeUnit.SECONDS);
        check(restored != null && sent.similar(new JSONObject(restored)), "restore original transaction on startup");
        System.out.println("PASS TV dynamic slots, anonymous error, owner, expiry, pending and asynchronous confirmation");
    }

    /** 覆盖两种更新请求、直看版本门槛、旧服务兼容和下载地址校验。 */
    private static void checkVersionDelivery(CmsAccountClient client, Gateway gateway) throws Exception {
        gateway.versionQuery = "platform=android-tv&versionCode=1&tvSdk=30&tvVariant=direct&downloadProtocol=1";
        CmsAppServices direct = new CmsAppServices(client, "android-tv", 1, 30, true);
        check(direct.initialization().version.required && direct.version().required, "direct update queries");
        gateway.versionQuery = "platform=android-tv&versionCode=1&tvSdk=30&tvVariant=scan&downloadProtocol=1";
        CmsAppServices scan = new CmsAppServices(client, "android-tv", 1, 30, false);
        check(scan.initialization().version.required && scan.version().required, "scan on Android 8+");
        String base = client.originKey();
        JSONObject data = new JSONObject().put("versionCode", 2).put("versionName", "0.7.20")
                .put("hasUpdate", true).put("noticeUpdate", true).put("sha256", "A".repeat(64))
                .put("sizeBytes", 1024L).put("minSdk", 26).put("variant", "direct")
                .put("downloadUrl", base + "/app.apk").put("browserDownloadUrl", base + "/info");
        CmsAppServices.Version offer = new CmsAppServices.Version(data, 1, base, 26);
        check(offer.downloadUrl.equals(base + "/app.apk") && offer.browserDownload.equals(base + "/info")
                && offer.sizeBytes == 1024L && offer.sha256.equals("a".repeat(64)) && offer.noticeUpdate,
                "verified download metadata");
        data.put("isForce", true);
        check(!new CmsAppServices.Version(data, 1, base, 25).updateAvailable, "no direct on Android 7");
        data.put("variant", "scan").put("minSdk", 23);
        check(new CmsAppServices.Version(data, 1, base, 23).downloadUrl.endsWith("/app.apk"), "scan on Android 6");
        data.put("sizeBytes", 129L * 1024 * 1024);
        check(new CmsAppServices.Version(data, 1, base, 26).downloadUrl.isEmpty(), "too large");
        data.put("sizeBytes", 1024).put("sha256", "invalid");
        check(new CmsAppServices.Version(data, 1, base, 26).downloadUrl.isEmpty(), "invalid digest");
        data.put("sha256", "b".repeat(64)).put("downloadUrl", "https://foreign.invalid/app.apk");
        check(new CmsAppServices.Version(data, 1, base, 26).downloadUrl.isEmpty(), "foreign APK blocked");
        checkApkHosts(data, base);
    }

    /** 独立下载域只承载可验包的 APK，不能经浏览器或备用地址放宽边界。 */
    private static void checkApkHosts(JSONObject data, String base) throws Exception {
        String primary = "https://download.wjys.top/tv/app.apk";
        String backup = "https://download-backup.wjys.top:443/tv/app.apk";
        data.put("downloadUrl", primary).put("backupDownloadUrl", backup).put("browserDownloadUrl", primary);
        CmsAppServices.Version dual = new CmsAppServices.Version(data, 1, base, 26);
        check(primary.equals(dual.downloadUrl) && backup.equals(dual.backupDownloadUrl)
                && dual.browserDownload.isEmpty(), "pinned primary and backup, no browser delegation");
        data.put("backupDownloadUrl", primary);
        check(new CmsAppServices.Version(data, 1, base, 26).backupDownloadUrl.isEmpty(), "deduplicate source");
        data.put("backupDownloadUrl", backup).put("downloadUrl", "https://untrusted.example/app.apk");
        CmsAppServices.Version fallback = new CmsAppServices.Version(data, 1, base, 26);
        check(backup.equals(fallback.downloadUrl) && fallback.backupDownloadUrl.isEmpty(), "trusted backup only");

        // 验证每个字段，防止主地址被拒绝时经备用地址或外部浏览器出站。
        for (String target : new String[] {
                "http://download.wjys.top/tv/app.apk", "https://download.wjys.top:8443/app.apk",
                "https://download.wjys.top.invalid/app.apk", "https://sub.download-backup.wjys.top/app.apk",
                "https://name@download.wjys.top/app.apk", "https://download.wjys.top@invalid.example/app.apk",
                "https://download.wjys.top/tv/info", primary + "?ticket=test", backup + "#fragment"
        }) {
            data.put("downloadUrl", target).put("backupDownloadUrl", target).put("browserDownloadUrl", target);
            CmsAppServices.Version blocked = new CmsAppServices.Version(data, 1, base, 26);
            check(blocked.downloadUrl.isEmpty() && blocked.backupDownloadUrl.isEmpty()
                    && blocked.browserDownload.isEmpty(), "untrusted APK origin or path");
        }
        data.put("sha256", "").put("downloadUrl", primary).put("backupDownloadUrl", backup)
                .put("browserDownloadUrl", backup);
        CmsAppServices.Version noHash = new CmsAppServices.Version(data, 1, base, 26);
        check(noHash.downloadUrl.isEmpty() && noHash.backupDownloadUrl.isEmpty()
                && noHash.browserDownload.isEmpty(), "no unverified APK via browser");
        data.put("browserDownloadUrl", base + "/old-download");
        check(new CmsAppServices.Version(data, 1, base, 26).browserDownload.equals(base + "/old-download"),
                "legacy same-origin browser URL retained");
    }

    static void offline() throws Exception {
        checkAds();
        Gateway gateway = new Gateway();
        CmsAccountClient client = new CmsAccountClient("https://127.0.0.1:18474", gateway, null, null);
        Memory store = new Memory();
        CmsAppServices app = new CmsAppServices(client, "android-tv", 1, 23, false);
        String config = app.initialization().officialConfig;
        check(config.endsWith("/cinema/tvbox/official/android-tv/config"), "TV profile");
        CmsAppServices.Init init = app.cachedInit();
        check(init.notices.size() == 2 && init.notices.get(0).isForce && init.notices.get(1).isTop
                && "摘要".equals(init.notices.get(1).body()), "startup notices and deduplication");
        check(init.version.required && init.version.browserDownload.endsWith("/tv.apk"), "startup upgrade");
        check(!new CmsAppServices.Version(new JSONObject().put("versionCode", 1).put("hasUpdate", true)
                .put("isForce", true), 1, client.originKey(), 23).required, "never force current version");
        client.fetchPublishedConfig(config);
        CmsAppServices.Version version = app.version();
        check(version.required && version.browserDownload.isEmpty(), "force update and reject foreign downloads");
        check(init.version.downloadUrl.isEmpty(), "old release uses browser only");
        checkVersionDelivery(client, gateway);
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
        if ("--offline".equals(args[0])) {
            // 当前测试进程启动了 TV 账号及广告常驻队列。
            try { offline(); }
            catch (Exception | AssertionError failure) { failure.printStackTrace(); System.exit(1); }
            System.exit(0);
        }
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
        CmsAppServices app = new CmsAppServices(client, "android-tv", 1, 23, false);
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
