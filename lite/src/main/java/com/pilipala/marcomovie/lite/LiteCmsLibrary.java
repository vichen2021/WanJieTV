package com.pilipala.marcomovie.lite;

import android.view.View;
import android.widget.TextView;
import com.pilipala.wjcms.CmsAccountSession;
import com.pilipala.wjcms.CmsLibrary;
import com.pilipala.wjcms.CmsLibraryPanel;
import java.io.IOException;

final class LiteCmsLibrary {
    private LiteCmsLibrary() {}

    static boolean enabled(LiteActivity a) {
        return LiteNoticeScreen.isConfigured(a);
    }

    static CmsLibrary.Item item(LiteActivity a, LiteCatalog.Site site, String id) {
        if (site == null || !official(a)) return null;
        return CmsLibrary.Item.of(site.sourceKey(), id);
    }

    private static boolean official(LiteActivity a) {
        return !a.officialConfig.isEmpty() && LiteCmsAccountScreen.services(a).officialConfiguration(
                a.catalogOrigin());
    }

    static void show(final LiteActivity a, boolean history) {
        a.base(history ? "观看历史" : "我的收藏", false);
        a.status.setVisibility(View.GONE);
        a.page.addView(new CmsLibraryPanel(a, LiteCmsAccountScreen.session(a), history,
                new CmsLibraryPanel.Playback() {
                    @Override public boolean supports(CmsLibrary.Row row) {
                        return site(a, row) != null;
                    }
                    @Override public void open(CmsLibrary.Row row) {
                        LiteCatalog.Site target = site(a, row);
                        if (target == null) return;
                        a.cmsHistory = row;
                        a.cmsHistoryOwner = LiteCmsAccountScreen.session(a).verifiedMemberId();
                        a.openHistoryOrFavorite(target.key, target.api, target.name, row.item.id, row.name);
                    }
                }, new Runnable() {
                    @Override public void run() { LiteCmsAccountScreen.show(a); }
                }, LiteActivity.COLOR_TEXT));
    }

    private static LiteCatalog.Site site(LiteActivity a, CmsLibrary.Row row) {
        if (row.item == null || !official(a)) return null;
        for (LiteCatalog.Site source : a.sites)
            if (source.supported && source.sourceKey().equals(row.item.source)) return source;
        return null;
    }

    static LiteStore.HistoryEntry resume(LiteActivity a, LiteCatalog.Site source, String id) {
        CmsLibrary.Item item = item(a, source, id);
        CmsLibrary.Row row = a.cmsHistory;
        CmsAccountSession account = LiteCmsAccountScreen.session(a);
        if (item == null || row == null || row.item == null || a.cmsHistoryOwner.isEmpty()
                || !a.cmsHistoryOwner.equals(account.verifiedMemberId())
                || !row.item.id.equals(item.id) || !row.item.source.equals(item.source)) return null;
        LiteStore.HistoryEntry entry = new LiteStore.HistoryEntry();
        entry.lineName = row.line;
        entry.epName = row.episode;
        entry.positionMs = (int) Math.min(Integer.MAX_VALUE, row.seekSeconds * 1000L);
        entry.durationMs = (int) Math.min(Integer.MAX_VALUE, row.totalSeconds * 1000L);
        return entry;
    }

    static void bind(final LiteActivity a, final CmsLibrary.Item item, final String name, final TextView button) {
        final CmsAccountSession session = LiteCmsAccountScreen.session(a);
        final String owner = session.verifiedMemberId();
        if (item == null) {
            button.setText("收藏暂不可用");
            button.setEnabled(false);
        } else if (owner.isEmpty()) {
            button.setText("登录后收藏");
            button.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { LiteCmsAccountScreen.show(a); }
            });
        } else {
            change(a, session, owner, item, name, button, null);
        }
    }

    static void loadLast(final LiteActivity a, final CmsLibrary.Item item,
            final Runnable showResume) {
        if (item == null) return;
        final CmsAccountSession session = LiteCmsAccountScreen.session(a);
        final String owner = session.verifiedMemberId();
        if (owner.isEmpty()) return;
        final int ticket = a.epoch;
        CmsAccountSession.enqueue(new Runnable() {
            @Override public void run() {
                if (!owner.equals(session.verifiedMemberId())) return;
                try {
                    final CmsLibrary.Row row = session.library().last(item);
                    a.ui.post(new Runnable() {
                        @Override public void run() {
                            if (!a.dead && a.epoch == ticket && owner.equals(session.verifiedMemberId())) {
                                a.cmsHistory = row;
                                a.cmsHistoryOwner = owner;
                                if (row != null) showResume.run();
                            }
                        }
                    });
                } catch (IOException ignored) {}
            }
        });
    }

    private static void change(final LiteActivity a, final CmsAccountSession session, final String owner,
            final CmsLibrary.Item item, final String name, final TextView button, final Boolean desired) {
        // Leaving the button enabled keeps its D-pad focus during the request.
        button.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {}
        });
        final int ticket = a.epoch;
        CmsAccountSession.enqueue(new Runnable() {
            @Override public void run() {
                if (!owner.equals(session.verifiedMemberId())) return;
                try {
                    final boolean current = desired == null ? session.library().checked(item)
                            : session.library().setFavorite(item, name, desired);
                    a.ui.post(new Runnable() {
                        @Override public void run() {
                            if (a.dead || a.epoch != ticket || !owner.equals(session.verifiedMemberId())) return;
                            button.setEnabled(true);
                            button.setText(current ? "♥ 已收藏" : "♡ 加入收藏");
                            button.setOnClickListener(new View.OnClickListener() {
                                @Override public void onClick(View v) {
                                    change(a, session, owner, item, name, button, !current);
                                }
                            });
                        }
                    });
                } catch (IOException failure) {
                    a.ui.post(new Runnable() {
                        @Override public void run() {
                            if (a.dead || a.epoch != ticket) return;
                            button.setEnabled(true);
                            button.setText("重试收藏");
                            button.setOnClickListener(new View.OnClickListener() {
                                @Override public void onClick(View v) { bind(a, item, name, button); }
                            });
                        }
                    });
                }
            }
        });
    }

    static void record(final LiteActivity a, final LiteStore.HistoryEntry entry,
            final CmsLibrary.Item item, final String owner) {
        if (item == null || owner.isEmpty()) return;
        final CmsAccountSession session = LiteCmsAccountScreen.session(a);
        CmsAccountSession.enqueue(new Runnable() {
            @Override public void run() {
                if (!owner.equals(session.verifiedMemberId())) return;
                try {
                    session.library().record(item, entry.vodName, entry.epName, entry.lineName,
                            entry.positionMs, entry.durationMs, "", entry.updatedAt);
                } catch (IOException ignored) {}
            }
        });
    }
}
