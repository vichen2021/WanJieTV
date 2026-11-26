package com.pilipala.marcomovie;

import android.widget.LinearLayout;
import com.pilipala.wjcms.CmsAccountSession;
import com.pilipala.wjcms.CmsLibrary;
import com.pilipala.wjcms.CmsLibraryPanel;
import java.io.IOException;

final class CmsLibraryScreen {
    private CmsLibraryScreen() {}

    static boolean enabled(MainActivity a) {
        return a.cmsConfigured;
    }

    static void show(MainActivity a, boolean history) {
        new SettingsScreen(a).page(history ? "观看历史" : "我的收藏", "");
        add(a, a.body, history);
    }

    static void add(MainActivity a, LinearLayout parent, boolean history) {
        if (a.privateMode) {
            parent.addView(a.text("隐私空间中的观看和收藏不会保存到账户", 16, MainActivity.MUTED));
            return;
        }
        parent.addView(new CmsLibraryPanel(a, CmsAccountScreen.session(a), history,
                new CmsLibraryPanel.Playback() {
                    @Override public boolean supports(CmsLibrary.Row row) {
                        return find(a, row) != null;
                    }

                    @Override public void open(CmsLibrary.Row row) {
                        Cms.Site site = find(a, row);
                        if (site == null) return;
                        if (history) {
                            WatchHistory.Entry entry = historyEntry(site, row);
                            a.resumeHistory(entry);
                        } else {
                            Cms.Video video = new Cms.Video();
                            video.id = row.item.id;
                            video.title = row.name;
                            a.open(new MainActivity.Screen(() -> a.detail(site, video)), true);
                        }
                    }
                }, () -> CmsAccountScreen.open(a), MobileTheme.of(a).textPrimary));
    }

    private static WatchHistory.Entry historyEntry(Cms.Site site, CmsLibrary.Row row) {
        WatchHistory.Entry entry = new WatchHistory.Entry();
        entry.site = site.key;
        entry.id = row.item.id;
        entry.title = row.name;
        entry.line = row.line;
        entry.episode = row.episode;
        entry.position = (int) Math.min(Integer.MAX_VALUE, row.seekSeconds * 1000L);
        entry.duration = (int) Math.min(Integer.MAX_VALUE, row.totalSeconds * 1000L);
        return entry;
    }

    interface HistoryReady {
        void accept(java.util.List<WatchHistory.Entry> entries, String owner);
    }

    static void loadHomeHistory(MainActivity a, LinearLayout anchor, HistoryReady ready) {
        if (a.privateMode || a.officialConfig == null) return;
        CmsAccountSession account = CmsAccountScreen.session(a);
        int generation = a.generation;
        CmsAccountSession.enqueue(() -> {
            String owner = account.verifiedMemberId();
            if (owner.isEmpty()) return;
            try {
                CmsLibrary.Page page = account.library().list(true, 0);
                a.ui.post(() -> {
                    if (!anchor.isAttachedToWindow() || generation != a.generation
                            || !owner.equals(account.verifiedMemberId())) return;
                    java.util.List<WatchHistory.Entry> entries = new java.util.ArrayList<>();
                    for (CmsLibrary.Row row : page.rows) {
                        Cms.Site site = find(a, row);
                        if (site != null) entries.add(historyEntry(site, row));
                    }
                    ready.accept(entries, owner);
                });
            } catch (IOException ignored) { }
        });
    }

    private static Cms.Site find(MainActivity a, CmsLibrary.Row row) {
        if (row.item == null || a.config == null || item(a, row.item.source, row.item.id) == null) return null;
        for (Cms.Site site : a.config.sites)
            if (row.item.source.equals(site.siteId()) && a.available(site)) return site;
        return null;
    }

    static CmsLibrary.Item item(MainActivity a, Cms.Site site, String id) {
        if (site == null || a.officialConfig == null || !a.officialConfig.sites.contains(site)) return null;
        return item(a, site.siteId(), id);
    }

    private static CmsLibrary.Item item(MainActivity a, String source, String item) {
        if (a.privateMode || a.config != a.officialConfig) return null;
        return CmsAccountScreen.services(a).officialItem(a.configOrigin, source, item);
    }

    static void bindFavorite(MainActivity a, Cms.Site site, Cms.Video video,
            android.view.View button, MobileIcons.IconView heart) {
        CmsAccountSession account = CmsAccountScreen.session(a);
        CmsLibrary.Item id = item(a, site, video.id);
        Object binding = new Object();
        heart.setTag(binding);
        heart.setIcon(MobileIcons.IC_HEART);
        heart.setTint(android.graphics.Color.WHITE);
        if (id == null || account == null) {
            button.setOnClickListener(v -> a.toast("此影片暂无法收藏"));
            return;
        }
        String owner = account.verifiedMemberId();
        if (owner.isEmpty()) {
            button.setOnClickListener(v -> CmsAccountScreen.open(a));
            return;
        }
        favorite(a, account, owner, id, video.title, button, heart, binding, null);
    }

    static void presentWithResume(MainActivity a, Cms.Site site, Cms.Video video,
            android.view.View anchor, MainActivity.Done<Cms.Video> present) throws Exception {
        a.cmsResume = null;
        a.cmsResumeOwner = "";
        CmsAccountSession account = CmsAccountScreen.session(a);
        CmsLibrary.Item id = item(a, site, video.id);
        String owner = account == null ? "" : account.verifiedMemberId();
        if (id == null || owner.isEmpty()) { present.accept(video); return; }
        int generation = a.generation;
        CmsAccountSession.enqueue(() -> {
            CmsLibrary.Row result = null;
            try {
                if (owner.equals(account.verifiedMemberId())) result = account.library().last(id);
            } catch (IOException ignored) { }
            CmsLibrary.Row row = result;
            a.ui.post(() -> {
                if (a.generation != generation || !anchor.isAttachedToWindow()) return;
                if (owner.equals(account.verifiedMemberId())) {
                    a.cmsResume = row;
                    a.cmsResumeOwner = owner;
                }
                try { present.accept(video); } catch (Exception e) { AppLog.w("CmsLibrary", "show detail", e); }
            });
        });
    }

    static WatchHistory.Entry bookmark(MainActivity a, Cms.Site site, Cms.Video video) {
        if (a.cmsResume == null) return null;
        for (Cms.Line line : video.lines) if (line.name.equals(a.cmsResume.line))
            for (Cms.Episode episode : line.episodes) if (episode.name.equals(a.cmsResume.episode))
                return resume(a, site, video, line, episode);
        return null;
    }

    static WatchHistory.Entry resume(MainActivity a, Cms.Site site, Cms.Video video,
            Cms.Line line, Cms.Episode episode) {
        CmsLibrary.Item item = item(a, site, video.id);
        CmsLibrary.Row row = a.cmsResume;
        CmsAccountSession account = CmsAccountScreen.session(a);
        if (item == null || row == null || row.item == null || account == null || line == null
                || a.cmsResumeOwner.isEmpty() || !a.cmsResumeOwner.equals(account.verifiedMemberId())
                || !row.item.source.equals(item.source) || !row.item.id.equals(item.id)
                || !row.line.equals(line.name) || !row.episode.equals(episode.name)) return null;
        WatchHistory.Entry entry = new WatchHistory.Entry();
        entry.site = site.key;
        entry.id = item.id;
        entry.title = row.name;
        entry.line = row.line;
        entry.episode = row.episode;
        entry.index = line.episodes.indexOf(episode);
        entry.position = (int) Math.min(Integer.MAX_VALUE, row.seekSeconds * 1000L);
        entry.duration = (int) Math.min(Integer.MAX_VALUE, row.totalSeconds * 1000L);
        return entry;
    }

    private static void favorite(MainActivity a, CmsAccountSession account, String owner,
            CmsLibrary.Item id, String title, android.view.View button, MobileIcons.IconView heart,
            Object binding, Boolean desired) {
        button.setOnClickListener(null);
        CmsAccountSession.enqueue(() -> {
            if (!owner.equals(account.verifiedMemberId())) return;
            try {
                boolean checked = desired == null ? account.library().checked(id)
                        : account.library().setFavorite(id, title, desired);
                a.ui.post(() -> {
                    if (heart.getTag() != binding || !owner.equals(account.verifiedMemberId())) return;
                    heart.setIcon(checked ? MobileIcons.IC_HEART_FILLED : MobileIcons.IC_HEART);
                    heart.setTint(checked ? 0xffff453a : android.graphics.Color.WHITE);
                    button.setContentDescription(checked ? "取消收藏" : "加入收藏");
                    button.setOnClickListener(v -> favorite(a, account, owner, id, title, button, heart, binding, !checked));
                });
            } catch (IOException failure) {
                a.ui.post(() -> {
                    if (heart.getTag() != binding) return;
                    if (desired != null) a.toast("收藏状态暂未确认");
                    button.setOnClickListener(v -> favorite(a, account, owner, id, title, button, heart, binding, null));
                });
            }
        });
    }

    static void record(MainActivity a, WatchHistory.Entry entry, String owner, CmsLibrary.Item id) {
        if (entry == null || owner.isEmpty() || id == null) return;
        CmsAccountSession account = CmsAccountScreen.session(a);
        if (account == null) return;
        CmsAccountSession.enqueue(() -> {
            if (!owner.equals(account.verifiedMemberId())) return;
            try {
                account.library().record(id, entry.title, entry.episode, entry.line,
                        entry.position, entry.duration, "", entry.updated);
            } catch (IOException failure) {
                // A failed online write creates no local history entry.
            }
        });
    }
}
