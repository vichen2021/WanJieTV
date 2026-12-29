package com.pilipala.marcomovie;

import android.graphics.Typeface;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.pilipala.wjcms.CmsNoticeClient;
import com.pilipala.wjcms.CmsAccountSession;
import com.pilipala.wjcms.CmsNoticeClient.Notice;
import com.pilipala.wjcms.CmsNoticeConfig;
import java.io.IOException;
import java.util.List;
import org.json.JSONException;

/** Native notice list and reading page with the app's existing navigation and focus. */
final class NoticeScreen {
    private final MainActivity a;
    private final CmsNoticeClient client;
    private final SettingsScreen settings;
    private List<Notice> notices;

    NoticeScreen(MainActivity activity) {
        a = activity;
        client = CmsNoticeConfig.client(a);
        settings = new SettingsScreen(a);
    }

    static boolean isConfigured(MainActivity activity) {
        return activity.cmsConfigured;
    }

    void open() {
        if (client.isConfigured()) a.open(new MainActivity.Screen(this::show), true);
    }

    void show() {
        page("公告");
        LinearLayout rows = a.vertical();
        a.body.addView(rows, new LinearLayout.LayoutParams(-1, -2));
        if (notices == null) load(rows);
        else renderNotices(rows, false);
    }

    private void page(String title) {
        if (!a.isTvDevice()) {
            settings.page(title, "");
            return;
        }
        a.renderPage("", "");
        TextView heading = a.text(title, 28, TvV17Theme.TEXT);
        heading.setTypeface(null, Typeface.BOLD);
        a.body.addView(heading);
        a.gap(a.body, 18);
    }

    /** 加载时使用独立状态行，成功、空结果和失败均由原列表替换 */
    private void load(LinearLayout rows) {
        rows.removeAllViews();
        TextView loading = a.text("正在加载公告…", 16, MainActivity.MUTED);
        BrandLogoLoaderView.setInline(loading, true);
        rows.addView(loading);
        int generation = a.generation;
        CmsAccountSession.enqueue(
                () -> {
                    try {
                        List<Notice> result =
                                client.fetch(CmsAccountScreen.session(a));
                        a.ui.post(
                                () -> {
                                    if (a.generation != generation || !rows.isAttachedToWindow())
                                        return;
                                    notices = result;
                                    renderNotices(rows, true);
                                });
                    } catch (IOException | JSONException failure) {
                        a.ui.post(
                                () -> {
                                    if (a.generation != generation || !rows.isAttachedToWindow())
                                        return;
                                    rows.removeAllViews();
                                    status(rows, "公告加载失败");
                                    View retry =
                                            settings.link(
                                                    rows,
                                                    "重试",
                                                    "",
                                                    "notice-retry",
                                                    () -> load(rows));
                                    if (a.isTvDevice()) retry.requestFocus();
                                });
                    }
                });
    }

    private void renderNotices(LinearLayout rows, boolean focusFirst) {
        rows.removeAllViews();
        if (notices.isEmpty()) {
            status(rows, "暂无公告");
            return;
        }
        View first = null;
        for (Notice notice : notices) {
            String caption = notice.metadata();
            if (!notice.intro.isEmpty()) {
                if (!caption.isEmpty()) caption += "\n";
                caption += preview(notice.intro, 160);
            }
            View row =
                    settings.link(
                            rows,
                            preview(notice.title, 120),
                            caption,
                            "notice:" + notice.id,
                            () -> a.open(new MainActivity.Screen(() -> detail(notice)), true));
            if (first == null) first = row;
        }
        if (focusFirst && a.isTvDevice()) first.requestFocus();
    }

    private void detail(Notice notice) {
        page(a.isTvDevice() ? notice.title : "公告");
        if (!a.isTvDevice()) {
            TextView title = a.text(notice.title, 24, MainActivity.WHITE);
            title.setTypeface(null, Typeface.BOLD);
            a.body.addView(title);
            a.gap(a.body, 8);
        }
        if (!notice.metadata().isEmpty()) {
            status(a.body, notice.metadata());
            a.gap(a.body, 12);
        }
        TextView prose = a.text(notice.body(), a.isTvDevice() ? 20 : 17, MainActivity.WHITE);
        prose.setLineSpacing(a.dp(5), 1f);
        prose.setAutoLinkMask(0);
        prose.setLinksClickable(false);
        if (a.isTvDevice()) {
            if (a.scroll instanceof TvScrollView) ((TvScrollView) a.scroll).readingMode = true;
            prose.setTag("primary");
            prose.setFocusable(true);
            prose.setFocusableInTouchMode(true);
        }
        a.body.addView(prose);
    }

    private void status(LinearLayout parent, String message) {
        parent.addView(a.text(message, 16, MainActivity.MUTED));
    }

    private static String preview(String text, int limit) {
        String singleLine = text.replace('\n', ' ').replace('\r', ' ');
        if (singleLine.length() <= limit) return singleLine;
        int end = Character.isHighSurrogate(singleLine.charAt(limit - 1)) ? limit - 1 : limit;
        return singleLine.substring(0, end) + "…";
    }
}
