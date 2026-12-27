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
        ACCOUNT,
        NOTICES,
        VERSION,
        FEEDBACK,
        FAVORITE,
        HISTORY,
        DOWNLOADS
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

        Version(JSONObject data, int installed, String origin) throws IOException {
            if (!(data.opt("hasUpdate") instanceof Boolean))
                throw new IOException("Invalid CMS version response");
            supported = !Boolean.FALSE.equals(data.opt("isSupported"));
            updateAvailable =
                    supported
                            && Boolean.TRUE.equals(data.opt("hasUpdate"))
                            && data.optInt("versionCode", 0) > installed;
            required = updateAvailable && Boolean.TRUE.equals(data.opt("isForce"));
            name = CmsNoticeClient.text(data, "versionName");
            notes = CmsNoticeClient.text(data, "description");
            // 两种下载地址均校验同源，不能把跨域页面作为升级入口。
            String browser =
                    sameOriginDownload(origin, CmsNoticeClient.text(data, "browserDownloadUrl"));
            browserDownload =
                    !updateAvailable
                            ? ""
                            : !browser.isEmpty()
                                    ? browser
                                    : sameOriginDownload(
                                            origin, CmsNoticeClient.text(data, "downloadUrl"));
        }
    }

    public static final class Init {
        public final List<Shortcut> shortcuts;
        public final Version version;
        public final String officialConfig;

        /** 首次启动待展示的强制或置顶公告 */
        public final List<CmsNoticeClient.Notice> notices;

        Init(
                List<Shortcut> shortcuts,
                Version version,
                String officialConfig,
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
    private volatile Init cachedInit;

    public CmsAppServices(CmsAccountClient client, String platform, int installed) {
        if (!platform.matches("android-(mobile|lite)"))
            throw new IllegalArgumentException("Unknown Android distribution");
        this.client = client;
        this.platform = platform;
        this.installed = installed;
    }

    /** 获取当前发行端的启动策略；没有匹配的发布配置时不导入其它通道 */
    public Init initialization() throws IOException {
        JSONObject data = get("config/init" + buildQuery() + "&includeAds=false");
        JSONObject version = data.optJSONObject("version");
        if (version == null) throw new IOException("Missing CMS startup version");
        JSONObject service = data.optJSONObject("contentService");
        String path = CmsAccountClient.ROOT + "cinema/tvbox/official/" + platform + "/config";
        URL config =
                service != null
                                && platform.equals(service.optString("code"))
                                && path.equals(service.optString("configPath"))
                        ? CmsNoticeClient.endpoint(client.originKey(), path)
                        : null;
        // 强制和置顶顺序以服务端为准，不展示同一条公告两次。
        List<CmsNoticeClient.Notice> notices = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        JSONArray items = data.optJSONArray("notices");
        for (int i = 0; items != null && i < items.length() && notices.size() < 5; i++) {
            JSONObject item = items.optJSONObject(i);
            if (item == null) continue;
            CmsNoticeClient.Notice notice = new CmsNoticeClient.Notice(item);
            if ((notice.isForce || notice.isTop)
                    && !notice.id.isEmpty()
                    && !notice.title.isEmpty()
                    && ids.add(notice.id)) notices.add(notice);
        }
        Init snapshot =
                new Init(
                        shortcuts(data.optJSONArray("navs")),
                        new Version(version, installed, client.originKey()),
                        config == null ? "" : config.toExternalForm(),
                        notices);
        cachedInit = snapshot;
        return snapshot;
    }

    public Init cachedInit() {
        return cachedInit;
    }

    /** 只有命中本端官方配置且实际接口为产品片库才允许同步会员记录 */
    public CmsLibrary.Item officialItem(
            String loadedOrigin, String source, String api, String item) {
        if (!officialConfiguration(loadedOrigin)) return null;
        URL expected =
                CmsNoticeClient.endpoint(
                        client.originKey(), CmsAccountClient.ROOT + "cinema/tvbox/vod");
        return expected != null && expected.toExternalForm().equals(api)
                ? CmsLibrary.Item.of(source, item)
                : null;
    }

    public boolean officialConfiguration(String loadedOrigin) {
        Init snapshot = cachedInit;
        return snapshot != null
                && !snapshot.officialConfig.isEmpty()
                && snapshot.officialConfig.equals(loadedOrigin);
    }

    public void initializeInBackground() {
        initializeInBackground(null);
    }

    public interface PublishedConfiguration {
        void received(String origin, String config);
    }

    /** API 14 也可接收策略，不依赖 java.util.function */
    public interface InitReceiver {
        void received(Init info);
    }

    /** 由平台记录启动失败，避免后台请求异常被静默吞掉。 */
    public interface InitFailure {
        void failed(IOException error);
    }

    public void initializeInBackground(final PublishedConfiguration receiver) {
        initializeInBackground(null, receiver);
    }

    /** 策略先到达界面，慢速片源下载不延迟公告或版本提示 */
    public void initializeInBackground(
            final InitReceiver onInit, final PublishedConfiguration receiver) {
        initializeInBackground(onInit, receiver, null);
    }

    public void initializeInBackground(
            final InitReceiver onInit, final PublishedConfiguration receiver,
            final InitFailure onFailure) {
        if (client.originKey().isEmpty()) return;
        STARTUP.execute(
                new Runnable() {
                    @Override
                    public void run() {
                        try {
                            Init info = initialization();
                            if (onInit != null) onInit.received(info);
                            if (receiver != null && !info.officialConfig.isEmpty())
                                receiver.received(
                                        info.officialConfig,
                                        client.fetchPublishedConfig(info.officialConfig));
                        } catch (IOException unavailable) {
                            if (onFailure != null) onFailure.failed(unavailable);
                        }
                    }
                });
    }

    public Version version() throws IOException {
        return new Version(get("version/check" + buildQuery()), installed, client.originKey());
    }

    /** 刷新产品导航，只接受可映射到本机页面的动作 */
    public List<Shortcut> navigation() throws IOException {
        return initialization().shortcuts;
    }

    private String buildQuery() {
        return "?platform=" + platform + "&versionCode=" + installed;
    }

    private static String sameOriginDownload(String origin, String candidate) {
        try {
            URI base = new URI(origin);
            URI target = new URI(candidate);
            if (!"https".equalsIgnoreCase(target.getScheme())
                    || target.getHost() == null
                    || !target.getHost().equalsIgnoreCase(base.getHost())
                    || effectivePort(target) != effectivePort(base)
                    || target.getUserInfo() != null
                    || target.getFragment() != null
                    || target.getPath() == null
                    || target.getPath().isEmpty()
                    || target.getPath().equals("/")) return "";
            return target.toASCIIString();
        } catch (URISyntaxException invalid) {
            return "";
        }
    }

    private static int effectivePort(URI uri) {
        return uri.getPort() == -1 ? 443 : uri.getPort();
    }

    private JSONObject get(String path) throws IOException {
        return client.request("GET", CmsAccountClient.ROOT + "app/" + path, null, null, false);
    }

    private static List<Shortcut> shortcuts(JSONArray entries) {
        List<Shortcut> shortcuts = new ArrayList<>();
        if (entries == null) return shortcuts;
        Set<Destination> seen = new HashSet<>();
        for (int i = 0; i < Math.min(entries.length(), 100); i++) {
            JSONObject item = entries.optJSONObject(i);
            if (item == null) continue;
            Object action = item.opt("action");
            if (!"Page".equals(action)
                    && (!(action instanceof Number) || ((Number) action).doubleValue() != 0))
                continue;
            Destination match =
                    destination(
                            CmsNoticeClient.text(item, "code"), CmsNoticeClient.text(item, "url"));
            if (match == null || seen.contains(match)) continue;
            String label = CmsNoticeClient.text(item, "name");
            if (label.isEmpty() || label.length() > 30) continue;
            seen.add(match);
            shortcuts.add(new Shortcut(match, label));
        }
        return shortcuts;
    }

    private static Destination destination(String code, String path) {
        if (code.equals("feedback") && path.equals("/user/feedback")) return Destination.FEEDBACK;
        if (code.equals("favorite") && path.equals("/user/favorite")) return Destination.FAVORITE;
        if (code.equals("history") && path.equals("/user/history")) return Destination.HISTORY;
        if (code.equals("download") && path.equals("/user/download")) return Destination.DOWNLOADS;
        if (code.equals("account") && path.equals("/user/profile")) return Destination.ACCOUNT;
        if (code.equals("notice") && path.equals("/settings/notices")) return Destination.NOTICES;
        if (code.equals("version") && path.equals("/settings/version")) return Destination.VERSION;
        return null;
    }
}
