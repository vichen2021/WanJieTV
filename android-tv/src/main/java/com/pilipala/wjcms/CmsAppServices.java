package com.pilipala.wjcms;

import java.io.IOException;
import java.net.URL;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

public final class CmsAppServices {
    private static final ExecutorService STARTUP = Executors.newSingleThreadExecutor();
    public enum Destination {
        ACCOUNT, NOTICES, VERSION, FEEDBACK, FAVORITE, HISTORY, DOWNLOADS
    }

    public static final class Shortcut {
        public final Destination destination;
        public final String label;

        Shortcut(Destination destination, String label) {
            this.destination = destination;
            this.label = label;
        }
    }

    public static final class Version {
        public final boolean supported;
        public final boolean updateAvailable;
        public final boolean required;
        public final String name;
        public final String notes;
        public final String browserDownload;
        public final int code;
        public final int minSdk;
        public final String variant;
        public final boolean noticeUpdate;
        public final long sizeBytes;
        public final String sha256;
        public final String downloadUrl;
        public final String backupDownloadUrl;

        /** 只向下载器提供兼容且有完整校验信息的同一安装包的可信主备地址。 */
        Version(JSONObject data, int installed, String origin, int sdk) {
            supported = !Boolean.FALSE.equals(data.opt("isSupported"));
            code = data.optInt("versionCode", 0);
            minSdk = data.optInt("minSdk", 0);
            variant = CmsNoticeClient.text(data, "variant");
            boolean compatible = minSdk <= sdk && (variant.isEmpty() || "scan".equals(variant)
                    || ("direct".equals(variant) && sdk >= 26));
            updateAvailable = supported && compatible && Boolean.TRUE.equals(data.opt("hasUpdate"))
                    && code > installed;
            required = updateAvailable && Boolean.TRUE.equals(data.opt("isForce"));
            noticeUpdate = updateAvailable && data.optBoolean("noticeUpdate");
            name = CmsNoticeClient.text(data, "versionName");
            notes = CmsNoticeClient.text(data, "description");
            sha256 = CmsNoticeClient.text(data, "sha256").toLowerCase(java.util.Locale.ROOT);
            sizeBytes = data.optLong("sizeBytes", 0L);
            // 无摘要的旧记录仅保留原浏览器入口。MB 显示值不能代替下载校验所用的精确字节数。
            boolean canVerify = updateAvailable && !name.isEmpty() && !variant.isEmpty()
                    && minSdk >= ("direct".equals(variant) ? 26 : 23)
                    && sizeBytes > 0 && sizeBytes <= 128L * 1024 * 1024 && sha256.matches("[a-f0-9]{64}");
            String apk = trustedDownload(origin, CmsNoticeClient.text(data, "downloadUrl"), canVerify);
            String backup = canVerify
                    ? trustedDownload(origin, CmsNoticeClient.text(data, "backupDownloadUrl"), true) : "";
            // 主地址失效时可直接使用可信备用地址。两者共用上面的长度、摘要和版本信息。
            downloadUrl = !canVerify ? "" : apk.isEmpty() ? backup : apk;
            backupDownloadUrl = backup.equals(downloadUrl) ? "" : backup;
            // 浏览器只能接收原 API 同源地址。旧记录没有校验信息时，apk 也仅通过同源检查。
            String browser = trustedDownload(origin, CmsNoticeClient.text(data, "browserDownloadUrl"), false);
            if (browser.isEmpty() && !canVerify) browser = apk;
            browserDownload = updateAvailable ? browser : "";
        }
    }

    public static final class Init {
        public final List<Shortcut> shortcuts;
        public final Version version;
        public final String officialConfig;
        public final List<CmsNoticeClient.Notice> notices;

        Init(List<Shortcut> shortcuts, Version version, String officialConfig,
                List<CmsNoticeClient.Notice> notices) {
            this.notices = notices;
            this.shortcuts = shortcuts;
            this.version = version;
            this.officialConfig = officialConfig;
        }
    }

    private final CmsAccountClient client;
    private final String platform;
    private final int installed;
    private final int sdk;
    private final String versionQuery;
    private volatile Init cachedInit;

    /** 启动和手动检查同时声明 TV 支持独立下载域名，不携带账号或设备标识。 */
    public CmsAppServices(CmsAccountClient client, String platform, int installed, int sdk, boolean direct) {
        if (!platform.matches("android-(mobile|tv|lite)"))
            throw new IllegalArgumentException("Unknown Android distribution");
        this.client = client;
        this.platform = platform;
        this.installed = installed;
        this.sdk = sdk;
        versionQuery = "?platform=" + platform + "&versionCode=" + installed
                + ("android-tv".equals(platform) ? "&tvSdk=" + sdk + "&tvVariant=" + (direct ? "direct" : "scan")
                        + "&downloadProtocol=1" : "");
    }

    /** 启动阶段一次读取公告、导航、兼容版本和官方配置入口。 */
    public Init initialization() throws IOException {
        // 旧网关未发布启动接口时仍能使用原来的 main 配置。
        String path = CmsAccountClient.ROOT + "cinema/tvbox/main/config";
        Version version = null;
        List<Shortcut> links = new ArrayList<>();
        List<CmsNoticeClient.Notice> notices = new ArrayList<>();
        try {
            JSONObject init = client.request("GET", CmsAccountClient.ROOT + "app/config/init"
                    + versionQuery + "&includeAds=false", null, null, false);
            JSONObject service = init.optJSONObject("contentService");
            String expected = CmsAccountClient.ROOT + "cinema/tvbox/official/" + platform + "/config";
            if (service != null && expected.equals(service.optString("configPath"))) path = expected;
            JSONObject data = init.optJSONObject("version");
            if (data != null) version = new Version(data, installed, client.originKey(), sdk);
            links = shortcuts(init.optJSONArray("navs"));
            // 启动仅展示有效的强制或置顶公告，普通公告留在公告列表。
            JSONArray items = init.optJSONArray("notices");
            Set<String> seen = new HashSet<>();
            for (int i = 0; items != null && i < items.length() && notices.size() < 5; i++) {
                JSONObject item = items.optJSONObject(i);
                if (item == null) continue;
                CmsNoticeClient.Notice notice = new CmsNoticeClient.Notice(item);
                if ((notice.isForce || notice.isTop) && !notice.id.isEmpty()
                        && !notice.title.isEmpty() && seen.add(notice.id)) notices.add(notice);
            }
        } catch (IOException unavailable) {
            // 启动信息不阻断本地播放和原配置读取。
        }
        URL config = CmsNoticeClient.endpoint(client.originKey(), path);
        if (config == null) throw new IOException("Missing CMS gateway");
        Init snapshot = new Init(links, version, config.toExternalForm(), notices);
        cachedInit = snapshot;
        return snapshot;
    }

    public Init cachedInit() {
        return cachedInit;
    }

    public CmsLibrary.Item officialItem(String loadedOrigin, String source, String api, String item) {
        if (!officialConfiguration(loadedOrigin)) return null;
        URL expected = CmsNoticeClient.endpoint(client.originKey(), CmsAccountClient.ROOT + "cinema/tvbox/vod");
        return expected != null && expected.toExternalForm().equals(api) ? CmsLibrary.Item.of(source, item) : null;
    }

    public boolean officialConfiguration(String loadedOrigin) {
        Init snapshot = cachedInit;
        return snapshot != null && !snapshot.officialConfig.isEmpty()
                && snapshot.officialConfig.equals(loadedOrigin);
    }

    public void initializeInBackground() {
        initializeInBackground(null);
    }

    public interface PublishedConfiguration {
        void received(String origin, String config);
    }

    public void initializeInBackground(final PublishedConfiguration receiver) {
        initializeInBackground(null, receiver, null);
    }

    /** 先交付启动策略，主动刷新失败时通知界面继续使用已有内容 */
    public void initializeInBackground(final java.util.function.Consumer<Init> onInit,
            final PublishedConfiguration receiver, final Runnable onUnavailable) {
        if (client.originKey().isEmpty()) {
            if (onUnavailable != null) onUnavailable.run();
            return;
        }
        STARTUP.execute(new Runnable() {
            @Override public void run() {
                try {
                    // 片源请求失败或延迟不影响强更和公告。
                    Init info = initialization();
                    if (onInit != null) onInit.accept(info);
                    if (receiver != null && !info.officialConfig.isEmpty())
                        receiver.received(info.officialConfig, client.fetchPublishedConfig(info.officialConfig));
                } catch (IOException unavailable) {
                    if (onUnavailable != null) onUnavailable.run();
                }
            }
        });
    }

    /** 手动检查与启动使用一致的版本筛选条件。 */
    public Version version() throws IOException {
        JSONObject data = client.request("GET", CmsAccountClient.ROOT + "app/version/check"
                + versionQuery, null, null, false);
        return new Version(data, installed, client.originKey(), sdk);
    }

    public List<Shortcut> navigation() throws IOException {
        JSONObject reply = client.request("GET", CmsAccountClient.ROOT + "app/app-management/shortcuts", null, null, false);
        JSONArray data = reply.optJSONArray("items");
        if (data == null) throw new IOException("Invalid CMS navigation");
        List<Shortcut> result = new ArrayList<>();
        Init snapshot = cachedInit;
        if (snapshot != null) result.addAll(snapshot.shortcuts);
        for (Shortcut shortcut : shortcuts(data)) {
            boolean found = false;
            for (Shortcut current : result) if (current.destination == shortcut.destination) found = true;
            if (!found) result.add(shortcut);
        }
        return result;
    }

    /** 保留原同源规则，另允许校验信息齐全的 APK 通过固定的 HTTPS 下载域名获取。 */
    private static String trustedDownload(String origin, String candidate, boolean allowApkHost) {
        try {
            URI base = new URI(origin);
            URI target = new URI(candidate);
            if (!"https".equalsIgnoreCase(target.getScheme()) || target.getHost() == null
                    || target.getUserInfo() != null
                    || target.getFragment() != null || target.getPath() == null
                    || target.getPath().isEmpty() || target.getPath().equals("/")) return "";
            if (target.getHost().equalsIgnoreCase(base.getHost()) && effectivePort(target) == effectivePort(base))
                return target.toASCIIString();
            // 独立下载域只承载静态 APK，不接受附带凭据的查询串或非标准端口。
            if (allowApkHost && effectivePort(target) == 443 && target.getRawQuery() == null
                    && target.getRawPath().endsWith(".apk")
                    && ("download.wjys.top".equalsIgnoreCase(target.getHost())
                            || "download-backup.wjys.top".equalsIgnoreCase(target.getHost())))
                return target.toASCIIString();
            return "";
        } catch (URISyntaxException invalid) {
            return "";
        }
    }

    private static int effectivePort(URI uri) {
        return uri.getPort() == -1 ? 443 : uri.getPort();
    }

    private static List<Shortcut> shortcuts(JSONArray entries) {
        List<Shortcut> shortcuts = new ArrayList<>();
        if (entries == null) return shortcuts;
        Set<Destination> seen = new HashSet<>();
        for (int i = 0; i < Math.min(entries.length(), 100); i++) {
            JSONObject item = entries.optJSONObject(i);
            if (item == null) continue;
            boolean navigation = item.optInt("action", -1) == 0;
            if (!navigation && item.optInt("jumpType", -1) != 2) continue;
            Destination match = destination(CmsNoticeClient.text(item, navigation ? "url" : "pagePath"));
            if (match == null || seen.contains(match)) continue;
            String label = CmsNoticeClient.text(item, navigation ? "name" : "title");
            if (label.isEmpty() || label.length() > 30) continue;
            seen.add(match);
            shortcuts.add(new Shortcut(match, label));
        }
        return shortcuts;
    }

    private static Destination destination(String path) {
        if (path.equals("/user/feedback")) return Destination.FEEDBACK;
        if (path.equals("/user/favorite")) return Destination.FAVORITE;
        if (path.equals("/user/history")) return Destination.HISTORY;
        if (path.equals("/user/download")) return Destination.DOWNLOADS;
        if (path.equals("/user/profile")) return Destination.ACCOUNT;
        if (path.equals("/settings/notices")) return Destination.NOTICES;
        if (path.equals("/settings/version")) return Destination.VERSION;
        return null;
    }
}
