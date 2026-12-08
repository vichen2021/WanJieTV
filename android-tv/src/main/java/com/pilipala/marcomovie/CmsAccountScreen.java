package com.pilipala.marcomovie;

import android.widget.LinearLayout;
import com.pilipala.wjcms.RewardVideoView;
import com.pilipala.wjcms.CmsAccountClient;
import com.pilipala.wjcms.CmsAccountPanel;
import com.pilipala.wjcms.CmsAccountSession;
import com.pilipala.wjcms.CmsEncryptedAccountStore;
import com.pilipala.wjcms.CmsNoticeConfig;
import com.pilipala.wjcms.CmsAppServices;
import com.pilipala.wjcms.CmsPublicPanel;

final class CmsAccountScreen {
    private static CmsAccountSession session;
    private static String sessionOrigin;
    private static CmsAppServices appServices;
    private static final String TITLE = "星汇账号";

    private CmsAccountScreen() {}

    static void open(MainActivity activity) {
        activity.open(new MainActivity.Screen(() -> show(activity)), true);
    }

    static void openFeedback(MainActivity activity) {
        activity.open(new MainActivity.Screen(() -> show(activity, true)), true);
    }

    static void show(MainActivity activity) {
        show(activity, false);
    }

    private static void show(MainActivity activity, boolean feedback) {
        // Preserve the standard settings shell and its existing return stack.
        activity.renderPage(feedback ? "意见反馈" : TITLE, "");
        CmsAccountSession account = session(activity);
        if (account == null) return;
        CmsAccountPanel panel = new CmsAccountPanel(activity, account, activity.isTvDevice(),
                MainActivity.WHITE, MainActivity.MUTED, TvV17Theme.OPAQUE_SURFACE, TvV17Theme.FOCUS);
        // Apply TV-only presentation without changing the shared mobile/Lite account panel.
        panel.setOnHierarchyChangeListener(new android.view.ViewGroup.OnHierarchyChangeListener() {
            @Override public void onChildViewAdded(android.view.View parent, android.view.View child) {
                // The shared panel owns this action; TV exposes it from Mine instead.
                if (child instanceof android.widget.Button
                        && "意见反馈".contentEquals(((android.widget.Button) child).getText())) {
                    child.setVisibility(android.view.View.GONE);
                }
                if (feedback && child instanceof android.widget.TextView) {
                    android.widget.TextView text = (android.widget.TextView) child;
                    if (!(child instanceof android.widget.Button)
                            && "意见反馈".contentEquals(text.getText())) {
                        child.setVisibility(android.view.View.GONE);
                    } else if (child instanceof android.widget.Button
                            && "返回账号".contentEquals(text.getText())) {
                        text.setText("返回我的");
                        child.setOnClickListener(v -> activity.onBackPressed());
                    }
                }
            }
            @Override public void onChildViewRemoved(android.view.View parent, android.view.View child) {}
        });
        panel.setProfileExtra((profile, refresh) -> {
            RewardVideoView reward = new RewardVideoView(activity, account,
                    profile.id, "android-tv", CmsNoticeConfig.origin(activity), refresh);
            for (int i = 0; i < reward.getChildCount(); i++) {
                android.view.View child = reward.getChildAt(i);
                if (child instanceof android.widget.Button) {
                    styleRewardButton(activity, (android.widget.Button) child);
                }
            }
            return reward;
        });
        if (feedback) panel.openFeedbackOnArrival();
        activity.body.addView(panel, new LinearLayout.LayoutParams(-1, -2));
    }

    private static void styleRewardButton(MainActivity a, android.widget.Button button) {
        button.setAllCaps(false);
        button.setTextColor(MainActivity.WHITE);
        button.setTextSize(17);
        button.setGravity(android.view.Gravity.CENTER);
        button.setMinHeight(a.dp(54));
        button.setPadding(a.dp(12), a.dp(8), a.dp(12), a.dp(8));
        button.setBackgroundTintList(null);
        android.graphics.drawable.StateListDrawable background =
                new android.graphics.drawable.StateListDrawable();
        background.addState(new int[] {android.R.attr.state_focused}, accountButtonShape(a, true));
        background.addState(new int[] {android.R.attr.state_pressed}, accountButtonShape(a, true));
        background.addState(new int[0], accountButtonShape(a, false));
        button.setBackground(background);
        button.setFocusable(true);
        button.setFocusableInTouchMode(a.isTvDevice());
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(-1, -2);
        size.bottomMargin = a.dp(12);
        button.setLayoutParams(size);
    }

    private static android.graphics.drawable.GradientDrawable accountButtonShape(
            MainActivity a, boolean focused) {
        android.graphics.drawable.GradientDrawable shape =
                new android.graphics.drawable.GradientDrawable();
        shape.setColor(TvV17Theme.OPAQUE_SURFACE);
        shape.setCornerRadius(a.dp(12));
        shape.setStroke(a.dp(focused ? 2 : 1), focused ? TvV17Theme.FOCUS : MainActivity.MUTED);
        return shape;
    }

    static CmsAccountSession session(MainActivity activity) {
        CmsAccountClient client =
                new CmsAccountClient(CmsNoticeConfig.origin(activity), null, null);
        if (client.originKey().isEmpty()) return null;
        if (session == null || !client.originKey().equals(sessionOrigin)) {
            sessionOrigin = client.originKey();
            CmsEncryptedAccountStore store =
                    new CmsEncryptedAccountStore(
                            activity.getApplicationContext(),
                            client.originKey(),
                            new CmsEncryptedAccountStore.Cipher() {
                                public String encrypt(String value) throws Exception {
                                    return SecureStorage.encrypt(value);
                                }

                                public String decrypt(String value) throws Exception {
                                    return SecureStorage.decrypt(value);
                                }
                            });
            session =
                    new CmsAccountSession(
                            client, store, "android-tv");
        }
        return session;
    }

    static CmsAppServices services(MainActivity a) {
        if (appServices == null)
            appServices = new CmsAppServices(new CmsAccountClient(CmsNoticeConfig.origin(a), null, null),
                    "android-tv", UpdateManager.installedCode(a));
        return appServices;
    }

    static void showPublic(MainActivity a, boolean navigation) {
        if (!navigation && !NoticeScreen.isConfigured(a)) {
            new UpdateScreen(a).show();
            return;
        }
        a.renderPage(navigation ? "服务导航" : "软件版本", "");
        CmsPublicPanel.Navigation links = navigation ? new CmsPublicPanel.Navigation() {
            @Override public boolean supports(CmsAppServices.Destination target) {
                return target != CmsAppServices.Destination.DOWNLOADS;
            }

            @Override public void open(CmsAppServices.Destination target) {
                if (target == CmsAppServices.Destination.FEEDBACK)
                    openFeedback(a);
                if (target == CmsAppServices.Destination.ACCOUNT) CmsAccountScreen.open(a);
                if (target == CmsAppServices.Destination.NOTICES) new NoticeScreen(a).open();
                if (target == CmsAppServices.Destination.VERSION)
                    a.open(new MainActivity.Screen(() -> showPublic(a, false)), true);
                if (target == CmsAppServices.Destination.FAVORITE)
                    a.open(new MainActivity.Screen(() -> new FavoritesScreen(a).show()), true);
                if (target == CmsAppServices.Destination.HISTORY)
                    a.open(new MainActivity.Screen(a::historyPage), true);
            }
        } : null;
        a.body.addView(new CmsPublicPanel(a, services(a), links,
                navigation ? null : () -> a.open(new MainActivity.Screen(() -> new UpdateScreen(a).show()), true),
                MainActivity.WHITE, UpdateManager.installedVersion(a)));
    }
}
