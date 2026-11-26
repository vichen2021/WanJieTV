package com.pilipala.marcomovie.lite;

import android.view.Gravity;
import android.view.View;
import android.widget.TextView;
import com.pilipala.wjcms.CmsNoticeClient;
import com.pilipala.wjcms.CmsNoticeClient.Notice;
import com.pilipala.wjcms.CmsNoticeConfig;
import java.io.IOException;
import java.util.List;
import javax.net.ssl.HttpsURLConnection;
import org.json.JSONException;

/** Native notice pages using Lite's API 14 widgets, TLS, and remote control styling. */
final class LiteNoticeScreen {
    private static final CmsNoticeClient.ConnectionConfigurer TLS =
            new CmsNoticeClient.ConnectionConfigurer() {
                @Override
                public void configure(HttpsURLConnection connection) throws IOException {
                    NetworkTls.configure(connection);
                }
            };

    private final LiteActivity a;
    private final CmsNoticeClient client;
    private List<Notice> notices;
    private Notice selected;

    LiteNoticeScreen(LiteActivity activity) {
        a = activity;
        client = CmsNoticeConfig.client(a);
    }

    static boolean isConfigured(LiteActivity activity) {
        return CmsNoticeConfig.client(activity).isConfigured();
    }

    void show() {
        page("公告");
        a.status.setText("正在加载公告…");
        final int request = a.epoch;
        a.activeWork =
                a.io.submit(
                        new Runnable() {
                            @Override
                            public void run() {
                                try {
                                    final List<Notice> result = client.fetch(TLS);
                                    a.ui.post(
                                            new Runnable() {
                                                @Override
                                                public void run() {
                                                    if (!isActive(request)) return;
                                                    notices = result;
                                                    renderList(null);
                                                }
                                            });
                                } catch (IOException | JSONException failure) {
                                    a.ui.post(
                                            new Runnable() {
                                                @Override
                                                public void run() {
                                                    if (isActive(request)) showError();
                                                }
                                            });
                                }
                            }
                        });
    }

    private void showError() {
        a.status.setText("公告加载失败");
        a.button(
                        "重试",
                        new Runnable() {
                            @Override
                            public void run() {
                                show();
                            }
                        })
                .requestFocus();
    }

    private boolean isActive(int request) {
        return !a.dead && a.epoch == request && a.noticeScreen == this;
    }

    private void page(String title) {
        a.inDetail = false;
        a.base(title, false);
        a.noticeScreen = this;
    }

    private void renderList(Notice restoreFocus) {
        if (notices.isEmpty()) {
            a.status.setText("暂无公告");
            return;
        }
        a.status.setVisibility(View.GONE);
        TextView target = null;
        for (final Notice item : notices) {
            String caption = item.metadata();
            String label = caption.isEmpty() ? item.title : item.title + "\n" + caption;
            TextView row =
                    a.button(
                            label,
                            new Runnable() {
                                @Override
                                public void run() {
                                    detail(item);
                                }
                            });
            row.setGravity(Gravity.CENTER_VERTICAL | Gravity.LEFT);
            row.setPadding(a.dp(16), 0, a.dp(16), 0);
            row.setMaxLines(2);
            row.setEllipsize(android.text.TextUtils.TruncateAt.END);
            row.getLayoutParams().height = a.dp(64);
            if (target == null || item == restoreFocus) target = row;
        }
        if (target != null) target.requestFocus();
    }

    private void detail(Notice notice) {
        selected = notice;
        page(notice.title);
        String metadata = notice.metadata();
        if (metadata.isEmpty()) a.status.setVisibility(View.GONE);
        else a.status.setText(metadata);
        TextView body = a.text(notice.body(), a.isTvOrLandscape() ? 20 : 17);
        body.setLineSpacing(a.dp(5), 1f);
        body.setAutoLinkMask(0);
        body.setLinksClickable(false);
        a.page.addView(body);
        a.mainScroll.requestFocus();
    }

    void back() {
        if (selected == null) {
            a.home(true);
            return;
        }
        Notice previous = selected;
        selected = null;
        page("公告");
        renderList(previous);
    }
}
