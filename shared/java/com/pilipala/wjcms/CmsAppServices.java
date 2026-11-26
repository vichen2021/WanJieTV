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

        Version(JSONObject data, int installed, String origin) {
            supported = !Boolean.FALSE.equals(data.opt("isSupported"));
            updateAvailable = supported && Boolean.TRUE.equals(data.opt("hasUpdate"))
                    && data.optInt("versionCode", 0) > installed;
            required = updateAvailable && Boolean.TRUE.equals(data.opt("isForce"));
            name = CmsNoticeClient.text(data, "versionName");
            notes = CmsNoticeClient.text(data, "description");
            browserDownload = updateAvailable ? sameOriginDownload(origin,
                    CmsNoticeClient.text(data, "browserDownloadUrl")) : "";
        }
    }

    public static final class Init {
        public final List<Shortcut> shortcuts;
        public final Version version;
        public final String officialConfig;

        Init(List<Shortcut> shortcuts, Version version, String officialConfig) {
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
        if (!platform.matches("android-(mobile|tv|lite)"))
            throw new IllegalArgumentException("Unknown Android distribution");
        this.client = client;
        this.platform = platform;
        this.installed = installed;
    }

    public Init initialization() throws IOException {
        JSONObject data = CmsAccountClient.requireObject(get("/config/init" + buildQuery() + "&includeAds=false"), "data");
        JSONObject version = data.optJSONObject("version");
        Init snapshot = new Init(shortcuts(data.optJSONArray("navs")),
                version == null ? null : new Version(version, installed, client.originKey()),
                officialConfig(data.optJSONObject("contentService")));
        cachedInit = snapshot;
        return snapshot;
    }

    public Init cachedInit() {
        return cachedInit;
    }

    public CmsLibrary.Item officialItem(String loadedOrigin, String source, String item) {
        if (!officialConfiguration(loadedOrigin)) return null;
        return CmsLibrary.Item.of(source, item);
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
        if (client.originKey().isEmpty()) return;
        STARTUP.execute(new Runnable() {
            @Override public void run() {
                try {
                    Init info = initialization();
                    if (receiver != null && !info.officialConfig.isEmpty())
                        receiver.received(info.officialConfig, client.fetchPublishedConfig(info.officialConfig));
                } catch (IOException unavailable) {
                    // Explicit navigation and version actions can still retry independently.
                }
            }
        });
    }

    public Version version() throws IOException {
        return new Version(CmsAccountClient.requireObject(get("/version/check" + buildQuery()), "data"),
                installed, client.originKey());
    }

    public List<Shortcut> navigation() throws IOException {
        JSONArray data = get("/nav/list").optJSONArray("data");
        if (data == null) throw new IOException("Invalid CMS navigation");
        return shortcuts(data);
    }

    private String buildQuery() {
        return "?platform=" + platform + "&versionCode=" + installed;
    }

    private static String sameOriginDownload(String origin, String candidate) {
        try {
            URI base = new URI(origin);
            URI target = new URI(candidate);
            if (!"https".equalsIgnoreCase(target.getScheme()) || target.getHost() == null
                    || !target.getHost().equalsIgnoreCase(base.getHost())
                    || effectivePort(target) != effectivePort(base) || target.getUserInfo() != null
                    || target.getFragment() != null || target.getPath() == null
                    || target.getPath().isEmpty() || target.getPath().equals("/")) return "";
            return target.toASCIIString();
        } catch (URISyntaxException invalid) {
            return "";
        }
    }

    private static int effectivePort(URI uri) {
        return uri.getPort() == -1 ? 443 : uri.getPort();
    }

    private JSONObject get(String path) throws IOException {
        return client.request("GET", "/api/app" + path, null, null, false);
    }

    private String officialConfig(JSONObject content) {
        if (content == null) return "";
        String code = CmsNoticeClient.text(content, "code");
        String path = CmsNoticeClient.text(content, "configPath");
        if (!code.matches("[A-Za-z0-9_-]{1,80}") || !path.equals("/api/app/tvbox/" + code + "/config"))
            return "";
        URL url = CmsNoticeClient.endpoint(client.originKey(), path);
        return url == null ? "" : url.toExternalForm();
    }

    private static List<Shortcut> shortcuts(JSONArray entries) {
        List<Shortcut> shortcuts = new ArrayList<>();
        if (entries == null) return shortcuts;
        Set<Destination> seen = new HashSet<>();
        for (int i = 0; i < Math.min(entries.length(), 100); i++) {
            JSONObject item = entries.optJSONObject(i);
            if (item == null) continue;
            Object action = item.opt("action");
            if (!"Page".equals(action) && (!(action instanceof Number) || ((Number) action).doubleValue() != 0))
                continue;
            Destination match = destination(CmsNoticeClient.text(item, "code"), CmsNoticeClient.text(item, "url"));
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
