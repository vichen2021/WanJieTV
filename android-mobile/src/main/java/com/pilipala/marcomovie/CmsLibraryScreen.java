package com.pilipala.marcomovie;

import android.content.SharedPreferences;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.pilipala.wjcms.CmsAccountSession;
import com.pilipala.wjcms.CmsLibrary;
import com.pilipala.wjcms.CmsLibraryPanel;
import java.io.IOException;

final class CmsLibraryScreen {
    private CmsLibraryScreen() {}

    /** 已指定产品服务的安装包不退回通用版片库 */
    static boolean enabled(MainActivity a) {
        return a.cmsOriginSupplied;
    }

    /** 返回播放发起方；隐私、错包或待验证会话均无归属，不等于游客 */
    static String playbackOwner(MainActivity a) {
        CmsAccountSession account = CmsAccountScreen.session(a);
        if (account == null) return "";
        boolean saved = account.hasSession();
        String id = account.verifiedMemberId();
        if (!id.isEmpty()) return "member:" + id;
        return saved ? "" : "guest";
    }

    /** 仅无登录会话的产品用户使用本机游客片库 */
    static boolean guest(MainActivity a) {
        return enabled(a) && "guest".equals(playbackOwner(a));
    }

    /** 非游客走账号或不可用提示，不回落到本机记录 */
    static boolean accountLibrary(MainActivity a) {
        return enabled(a) && !guest(a);
    }

    /** 选择当前允许读取和写入的本机片库；null 表示禁止读写 */
    static SharedPreferences localPrefs(MainActivity a) {
        if (!enabled(a)) return a.prefs;
        return guest(a) ? a.getSharedPreferences("wjys-mobile-guest-library", 0) : null;
    }

    /** 提供当前归属的收藏快照，不从旧偏好回填 */
    static String localFavorites(MainActivity a) {
        SharedPreferences store = localPrefs(a);
        return store == null ? "[]" : store.getString(Prefs.FAVORITES, "[]");
    }

    /** 在完整页面与“我的”复用同一片库列表 */
    static void show(MainActivity a, boolean history) {
        new SettingsScreen(a).page(history ? "观看历史" : "我的收藏", "", MobileTheme.of(a));
        LinearLayout list = a.vertical();
        list.setBackgroundColor(MobileTheme.of(a).bgSheet);
        a.body.addView(list);
        Runnable refresh = () -> show(a, history);
        if (history) MobileLibraryPage.renderHistoryList(a, list, refresh);
        else MobileLibraryPage.renderFavoritesList(a, list, refresh);
    }

    /** 待确认会话只提供重试，已验证会员使用共享账号片库 */
    static void add(MainActivity a, LinearLayout parent, boolean history) {
        if (a.privateMode) {
            parent.addView(a.text("隐私空间中的观看和收藏不会保存到账户", 16, MainActivity.MUTED));
            return;
        }
        CmsAccountSession session = CmsAccountScreen.session(a);
        if (session == null) {
            parent.addView(a.text("暂时无法加载，请稍后重试", 16, MobileTheme.of(a).textSecondary));
            return;
        }
        // 磁盘中的会话不等于服务端已确认的会员，重试走原有账号面板。
        if (session.verifiedMemberId().isEmpty()) {
            parent.addView(a.text("暂时无法同步，请检查账号状态", 14, MobileTheme.of(a).textSecondary));
            parent.addView(a.navButton("查看账号", "mobile-library-account-retry", () -> CmsAccountScreen.open(a)));
            return;
        }
        parent.addView(new CmsLibraryPanel(a, session, history,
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
        if (!a.cmsConfigured || a.privateMode || a.officialConfig == null) return;
        CmsAccountSession account = CmsAccountScreen.session(a);
        if (account == null) return;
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
        if (row.item == null || a.config == null) return null;
        for (Cms.Site site : a.config.sites)
            if (row.item.source.equals(site.siteId()) && item(a, site, row.item.id) != null
                    && a.available(site)) return site;
        return null;
    }

    /** 绑定实际发布配置和站点实例，由共享网关验证该站自己的 VOD 地址 */
    static CmsLibrary.Item item(MainActivity a, Cms.Site site, String id) {
        if (!a.cmsConfigured || a.privateMode || site == null || a.officialConfig == null || a.config != a.officialConfig
                || !a.officialConfig.sites.contains(site)) return null;
        return CmsAccountScreen.services(a).officialItem(a.configOrigin, site.siteId(), site.api, id);
    }

    /** 绑定手机收藏控件；迷你播放器只有文字，首页和详情另有心形图标 */
    static void bindFavorite(MainActivity a, Cms.Site site, Cms.Video video,
            android.view.View button, MobileIcons.IconView heart, TextView label) {
        CmsAccountSession account = CmsAccountScreen.session(a);
        CmsLibrary.Item id = item(a, site, video.id);
        Object binding = new Object();
        // 首页会就地换片，保留原控件的导航标签并单独标记这次绑定。
        button.setTag(R.id.cms_favorite_binding, binding);
        if (heart != null) {
            heart.setIcon(MobileIcons.IC_HEART);
            heart.setTint(android.graphics.Color.WHITE);
        }
        if (id == null || account == null) {
            if (label != null) label.setText("暂不可收藏");
            button.setOnClickListener(v -> a.toast("此影片暂无法收藏"));
            return;
        }
        String owner = account.verifiedMemberId();
        if (owner.isEmpty()) {
            if (label != null) label.setText("查看账号");
            button.setOnClickListener(v -> CmsAccountScreen.open(a));
            return;
        }
        favorite(a, account, owner, id, video.title, button, heart, label, binding, null);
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

    /** 异步读取或更新会员收藏，只回绘同一个控件上最新的影片 */
    private static void favorite(MainActivity a, CmsAccountSession account, String owner,
            CmsLibrary.Item id, String title, android.view.View button, MobileIcons.IconView heart,
            TextView label, Object binding, Boolean desired) {
        button.setOnClickListener(null);
        CmsAccountSession.enqueue(() -> {
            if (!owner.equals(account.verifiedMemberId())) return;
            try {
                boolean checked = desired == null ? account.library().checked(id)
                        : account.library().setFavorite(id, title, desired);
                a.ui.post(() -> {
                    if (button.getTag(R.id.cms_favorite_binding) != binding || !owner.equals(account.verifiedMemberId())) return;
                    if (heart != null) {
                        heart.setIcon(checked ? MobileIcons.IC_HEART_FILLED : MobileIcons.IC_HEART);
                        heart.setTint(checked ? 0xffff453a : android.graphics.Color.WHITE);
                    }
                    if (label != null) label.setText(checked ? "已收藏" : "收藏");
                    button.setContentDescription(checked ? "取消收藏" : "加入收藏");
                    button.setOnClickListener(v -> favorite(a, account, owner, id, title, button, heart, label, binding, !checked));
                });
            } catch (IOException failure) {
                a.ui.post(() -> {
                    if (button.getTag(R.id.cms_favorite_binding) != binding || !owner.equals(account.verifiedMemberId())) return;
                    if (label != null) label.setText("重试");
                    button.setContentDescription("重试查询收藏状态");
                    if (desired != null) a.toast("收藏状态暂未确认");
                    button.setOnClickListener(v -> favorite(a, account, owner, id, title, button, heart, label, binding, null));
                });
            }
        });
    }

    /** 将播放进度交给发起播放的游客或会员，切换归属后丢弃旧回调 */
    static void record(MainActivity a, WatchHistory.Entry entry, String owner, CmsLibrary.Item id) {
        if (entry == null || owner.isEmpty() || !owner.equals(playbackOwner(a))) return;
        if ("guest".equals(owner)) {
            WatchHistory.enqueueUpsert(a.historyPersistence(), entry);
            return;
        }
        if (id == null) return; // 第三方片源不得写入会员片库。
        CmsAccountSession account = CmsAccountScreen.session(a);
        CmsAccountSession.enqueue(() -> {
            if (!owner.equals("member:" + account.verifiedMemberId())) return;
            try {
                account.library().record(id, entry.title, entry.episode, entry.line,
                        entry.position, entry.duration, "", entry.updated);
            } catch (IOException failure) {
                // 离线上报失败不写入游客库，也不向其它账号重放。
            }
        });
    }
}
