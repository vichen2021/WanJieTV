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
        URL config = CmsNoticeClient.endpoint(client.originKey(), CmsAccountClient.ROOT + "cinema/tvbox/main/config");
        if (config == null) throw new IOException("Missing CMS gateway");
        Init snapshot = new Init(new ArrayList<>(), null, config.toExternalForm());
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
        throw new IOException("TV uses the installed edition update channel");
    }

    public List<Shortcut> navigation() throws IOException {
        JSONObject reply = client.request("GET", CmsAccountClient.ROOT + "app/app-management/shortcuts", null, null, false);
        JSONArray data = reply.optJSONArray("items");
        if (data == null) throw new IOException("Invalid CMS navigation");
        return shortcuts(data);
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

    private static List<Shortcut> shortcuts(JSONArray entries) {
        List<Shortcut> shortcuts = new ArrayList<>();
        if (entries == null) return shortcuts;
        Set<Destination> seen = new HashSet<>();
        for (int i = 0; i < Math.min(entries.length(), 100); i++) {
            JSONObject item = entries.optJSONObject(i);
            if (item == null) continue;
            if (item.optInt("jumpType", -1) != 2) continue;
            Destination match = destination(CmsNoticeClient.text(item, "pagePath"));
            if (match == null || seen.contains(match)) continue;
            String label = CmsNoticeClient.text(item, "title");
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
