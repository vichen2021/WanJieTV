package com.pilipala.marcomovie;

import android.widget.LinearLayout;
import android.widget.TextView;
import com.pilipala.wjcms.CmsAccountSession;
import com.pilipala.wjcms.CmsLibrary;
import com.pilipala.wjcms.CmsLibraryPanel;
import java.io.IOException;

final class CmsLibraryScreen {
    private static final java.util.WeakHashMap<TextView, Object> bindings = new java.util.WeakHashMap<>();

    private CmsLibraryScreen() {}

    private interface ResumeReady {
        void accept(WatchHistory.Entry bookmark);
    }

    static boolean enabled(MainActivity a) {
        return NoticeScreen.isConfigured(a);
    }

    // An unverified or expired member session must never fall back to guest storage.
    static boolean guest(MainActivity a) {
        if (a.privateMode || !enabled(a)) return false;
        CmsAccountSession account = CmsAccountScreen.session(a);
        return account != null && !account.hasSession() && account.verifiedMemberId().isEmpty();
    }

    static void show(MainActivity a, boolean history) {
        a.renderPage("", "");
        if (a.pageAds != null) a.pageAds.banner(null, history ? "History" : "Favorites");
        if (history) HomeDock.attach(a, "nav-history", a.scroll);
        else a.scroll.setBackgroundColor(0xff0c121b);
        a.body.setPadding(a.dp(28), a.dp(16), a.dp(28), a.dp(32));
        add(a, a.body, history);
    }

    static void add(MainActivity a, LinearLayout parent, boolean history) {
        if (a.privateMode) {
            parent.addView(a.text("隐私空间中的观看和收藏不会保存到账户", 16, MainActivity.MUTED));
            return;
        }
        parent.addView(new TvCmsLibraryPanel(a, CmsAccountScreen.session(a), history,
                new CmsLibraryPanel.Playback() {
                    @Override public boolean supports(CmsLibrary.Row row) {
                        return find(a, row) != null;
                    }

                    @Override public void open(CmsLibrary.Row row) {
                        Cms.Site site = find(a, row);
                        if (site == null) return;
                        if (history) {
                            WatchHistory.Entry entry = new WatchHistory.Entry();
                            entry.site = site.key;
                            entry.id = row.item.id;
                            entry.title = row.name;
                            entry.line = row.line;
                            entry.episode = row.episode;
                            entry.position = (int) Math.min(Integer.MAX_VALUE, row.seekSeconds * 1000L);
                            entry.duration = (int) Math.min(Integer.MAX_VALUE, row.totalSeconds * 1000L);
                            a.resumeHistory(entry);
                        } else {
                            Cms.Video video = new Cms.Video();
                            video.id = row.item.id;
                            video.title = row.name;
                            a.open(new MainActivity.Screen(() -> a.detail(site, video)), true);
                        }
                    }
                }, () -> CmsAccountScreen.open(a), MainActivity.WHITE));
    }

    static Cms.Site find(MainActivity a, CmsLibrary.Row row) {
        if (row.item == null || a.config == null) return null;
        for (Cms.Site site : a.config.sites)
            if (item(a, site, row.item.id) != null && a.available(site)) return site;
        return null;
    }

    static CmsLibrary.Item item(MainActivity a, Cms.Site site, String item) {
        if (!enabled(a) || a.privateMode || a.config == null || a.config != a.officialConfig
                || site == null || !a.config.sites.contains(site) || !"cinema".equals(site.key)) return null;
        return CmsAccountScreen.services(a).officialItem(a.configOrigin, site.siteId(), site.api, item);
    }

    static boolean online(MainActivity a, Cms.Site site, Cms.Video video) {
        return video != null && item(a, site, video.id) != null;
    }

    static void bindFavorite(MainActivity a, Cms.Site site, Cms.Video video, TextView button, boolean icon) {
        Object binding = new Object();
        bindings.put(button, binding);
        CmsLibrary.Item item = item(a, site, video.id);
        CmsAccountSession account = CmsAccountScreen.session(a);
        if (item == null || account == null) {
            button.setText(icon ? "♡" : "收藏暂不可用");
            button.setOnClickListener(v -> a.toast("此影片暂无法收藏"));
            return;
        }
        String owner = account.verifiedMemberId();
        if (owner.isEmpty()) {
            button.setText(icon ? "♡" : "登录后收藏");
            button.setOnClickListener(v -> CmsAccountScreen.open(a));
            return;
        }
        favorite(a, account, owner, item, video.title, button, icon, null, binding);
    }

    static void loadResume(MainActivity a, Cms.Site site, Cms.Video video, TextView anchor,
            ResumeReady finished) {
        Object binding = new Object();
        bindings.put(anchor, binding);
        CmsLibrary.Item item = item(a, site, video.id);
        CmsAccountSession account = CmsAccountScreen.session(a);
        if (item == null || account == null) return;
        String owner = account.verifiedMemberId();
        if (owner.isEmpty()) return;
        int generation = a.generation;
        CmsAccountSession.enqueue(() -> {
            if (!owner.equals(account.verifiedMemberId())) return;
            try {
                CmsLibrary.Row row = account.library().last(item);
                a.ui.post(() -> {
                    if (bindings.get(anchor) != binding || !anchor.isAttachedToWindow() || generation != a.generation
                            || !owner.equals(account.verifiedMemberId())) return;
                    a.cmsResume = row;
                    a.cmsResumeOwner = owner;
                    if (row == null) return;
                    for (Cms.Line line : video.lines) if (row.line.equals(line.name)) {
                        for (Cms.Episode episode : line.episodes) if (row.episode.equals(episode.name)) {
                            WatchHistory.Entry entry = resume(a, site, video, line, episode);
                            if (entry != null) finished.accept(entry);
                            return;
                        }
                        return;
                    }
                });
            } catch (IOException ignored) {}
        });
    }

    static void bindResume(MainActivity a, Cms.Site site, Cms.Video video, TextView button) {
        a.cmsResume = null;
        a.cmsResumeOwner = "";
        loadResume(a, site, video, button, entry -> applyResume(a, site, video, button, entry));
    }

    static void applyCachedResume(MainActivity a, Cms.Site site, Cms.Video video, TextView button) {
        CmsLibrary.Row row = a.cmsResume;
        if (row == null) return;
        for (Cms.Line line : video.lines) if (row.line.equals(line.name)) {
            for (Cms.Episode episode : line.episodes) if (row.episode.equals(episode.name)) {
                WatchHistory.Entry entry = resume(a, site, video, line, episode);
                if (entry != null) applyResume(a, site, video, button, entry);
                return;
            }
            return;
        }
    }

    private static void applyResume(MainActivity a, Cms.Site site, Cms.Video video, TextView button,
            WatchHistory.Entry entry) {
        EpisodeSelection selection = a.current == null ? null : a.current.selection;
        if (selection != null && selection.manuallySelected && !entry.line.equals(selection.line)) return;
        String owner = a.cmsResumeOwner;
        int generation = a.generation;
        button.setText("► 继续播放 · " + TvV17DetailScreen.formatEpisodeLabel(entry.episode));
        button.setOnClickListener(v -> {
            if (a.generation != generation || !button.isAttachedToWindow()) return;
            CmsAccountSession account = CmsAccountScreen.session(a);
            CmsLibrary.Row current = a.cmsResume;
            if (account != null && owner.equals(account.verifiedMemberId())
                    && owner.equals(a.cmsResumeOwner) && current != null && current.item != null
                    && current.item.source.equals(site.siteId()) && current.item.id.equals(video.id)
                    && current.line.equals(entry.line) && current.episode.equals(entry.episode)
                    && (selection == null || !selection.manuallySelected || entry.line.equals(selection.line))) {
                a.playBookmark(site, video, entry);
                return;
            }
            Cms.Line fallback = video.lines.get(SourcePreferences.lineIndex(a, video));
            if (selection != null && selection.manuallySelected) {
                for (Cms.Line choice : video.lines) if (choice.name.equals(selection.line)) {
                    fallback = choice;
                    break;
                }
            }
            a.resumeAt = 0;
            a.resolvePlayer(site, video, fallback, fallback.episodes.get(0));
        });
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
            CmsLibrary.Item item, String title, TextView button, boolean icon, Boolean desired, Object binding) {
        // Keep remote focus on the action while an in-flight request owns the click.
        button.setOnClickListener(v -> {});
        CmsAccountSession.enqueue(() -> {
            if (!owner.equals(account.verifiedMemberId())) return;
            try {
                boolean current = desired == null ? account.library().checked(item)
                        : account.library().setFavorite(item, title, desired);
                a.ui.post(() -> {
                    if (bindings.get(button) != binding || !button.isAttachedToWindow() || !owner.equals(account.verifiedMemberId())) return;
                    button.setText(icon ? (current ? "♥" : "♡") : (current ? "♥ 已收藏" : "♡ 加入收藏"));
                    button.setContentDescription(current ? "取消收藏" : "加入收藏");
                    button.setSelected(current);
                    if (a.isTvDevice() && !icon && button instanceof android.widget.Button)
                        DetailScreen.styleGlassButton(a, (android.widget.Button) button, button.hasFocus(), current);
                    button.setEnabled(true);
                    button.setOnClickListener(v -> favorite(a, account, owner, item, title, button, icon, !current, binding));
                });
            } catch (IOException failure) {
                a.ui.post(() -> {
                    if (bindings.get(button) != binding || !button.isAttachedToWindow()) return;
                    button.setEnabled(true);
                    button.setOnClickListener(v -> bindFavorite(a, findSite(a, item.source), video(item, title), button, icon));
                    button.setText(icon ? "♡" : "重试收藏");
                    if (desired != null) a.toast("收藏状态暂未确认");
                });
            }
        });
    }

    private static Cms.Site findSite(MainActivity a, String source) {
        if (a.config != null) for (Cms.Site site : a.config.sites)
            if (source.equals(site.siteId())) return site;
        Cms.Site unavailable = new Cms.Site();
        unavailable.key = source;
        return unavailable;
    }

    private static Cms.Video video(CmsLibrary.Item item, String title) {
        Cms.Video result = new Cms.Video();
        result.id = item.id;
        result.title = title;
        return result;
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
