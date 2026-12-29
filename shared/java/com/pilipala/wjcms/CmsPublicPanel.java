package com.pilipala.wjcms;

import android.content.Context;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class CmsPublicPanel extends LinearLayout {
    public interface Navigation {
        boolean supports(CmsAppServices.Destination destination);
        void open(CmsAppServices.Destination destination);
    }

    private static final ExecutorService WORK = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private final CmsAppServices services;
    private final Navigation navigation;
    private final Runnable signedUpdateFlow;
    private final int textColor;
    private final String installedVersion;
    private int request;
    private boolean mounted;

    public CmsPublicPanel(Context context, CmsAppServices services, Navigation navigation,
            Runnable signedUpdateFlow, int textColor, String installedVersion) {
        super(context);
        this.services = services;
        this.navigation = navigation;
        this.signedUpdateFlow = signedUpdateFlow;
        this.textColor = textColor;
        this.installedVersion = installedVersion;
        setOrientation(VERTICAL);
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        mounted = true;
        load();
    }

    @Override protected void onDetachedFromWindow() {
        mounted = false;
        request++;
        super.onDetachedFromWindow();
    }

    /** 版本和导航共用等待状态，返回内容时整行卸载 */
    private void load() {
        removeAllViews();
        TextView waiting = text("正在加载…");
        if (getContext() instanceof CmsLoadingHost) ((CmsLoadingHost) getContext()).showLoading(waiting);
        final int ticket = ++request;
        WORK.execute(new Runnable() {
            @Override public void run() {
                try {
                    if (navigation != null) {
                        final List<CmsAppServices.Shortcut> shortcuts = services.navigation();
                        post(ticket, new Runnable() {
                            @Override public void run() { showNavigation(shortcuts); }
                        });
                    } else {
                        final CmsAppServices.Version version = services.version();
                        post(ticket, new Runnable() {
                            @Override public void run() { showVersion(version); }
                        });
                    }
                } catch (IOException failure) {
                    post(ticket, new Runnable() {
                        @Override public void run() { showError(); }
                    });
                }
            }
        });
    }

    private void post(final int ticket, final Runnable action) {
        MAIN.post(new Runnable() {
            @Override public void run() {
                if (mounted && ticket == request) action.run();
            }
        });
    }

    private void showNavigation(List<CmsAppServices.Shortcut> shortcuts) {
        removeAllViews();
        int count = 0;
        for (final CmsAppServices.Shortcut shortcut : shortcuts) {
            if (!navigation.supports(shortcut.destination)) continue;
            Button button = action(shortcut.label, new Runnable() {
                @Override public void run() { navigation.open(shortcut.destination); }
            });
            if (count++ == 0 && !isInTouchMode()) button.requestFocus();
        }
        if (count == 0) text("暂无导航");
    }

    private void showVersion(CmsAppServices.Version version) {
        removeAllViews();
        text("当前版本 " + installedVersion);
        if (!version.supported) text("当前发行版暂不支持此版本查询");
        else if (!version.updateAvailable) text("当前暂无更新");
        else {
            TextView title = text(version.name.isEmpty() ? "有可用更新" : "新版本 " + version.name);
            title.setTypeface(null, Typeface.BOLD);
            if (version.required) text("此版本需要更新");
            if (!version.notes.isEmpty()) text(version.notes);
            if (!version.browserDownload.isEmpty()) openBrowserAction(version.browserDownload);
        }
        addSignedUpdateAction();
    }

    private void openBrowserAction(final String verifiedUrl) {
        action("在浏览器下载", new Runnable() {
            @Override public void run() {
                try {
                    getContext().startActivity(new android.content.Intent(android.content.Intent.ACTION_VIEW,
                            android.net.Uri.parse(verifiedUrl)));
                } catch (android.content.ActivityNotFoundException unavailable) {
                    text("此设备没有可用的浏览器");
                }
            }
        });
    }

    private void showError() {
        removeAllViews();
        text(navigation == null ? "暂时无法检查版本" : "暂时无法加载导航");
        Button retry = action("重试", new Runnable() {
            @Override public void run() { load(); }
        });
        if (!isInTouchMode()) retry.requestFocus();
        addSignedUpdateAction();
    }

    private void addSignedUpdateAction() {
        if (signedUpdateFlow != null) action("检查并安装软件更新", signedUpdateFlow);
    }

    private TextView text(String value) {
        TextView row = new TextView(getContext());
        row.setText(value);
        row.setTextSize(17);
        row.setTextColor(textColor);
        row.setPadding(0, 0, 0, dp(12));
        row.setAutoLinkMask(0);
        row.setLinksClickable(false);
        addView(row);
        return row;
    }

    private Button action(String label, final Runnable click) {
        Button button = new Button(getContext());
        button.setAllCaps(false);
        button.setText(label);
        button.setTextSize(17);
        button.setMinHeight(dp(50));
        button.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View view) { click.run(); }
        });
        addView(button, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        return button;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
