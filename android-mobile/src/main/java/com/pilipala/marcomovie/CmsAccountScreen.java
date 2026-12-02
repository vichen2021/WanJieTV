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
    private static final String TITLE = "玩界账号";

    private CmsAccountScreen() {}

    static void open(MainActivity activity) {
        activity.open(new MainActivity.Screen(() -> show(activity)), true);
    }

    static void show(MainActivity activity) {
        show(activity, false);
    }

    private static void show(MainActivity activity, boolean feedback) {
        // Preserve the standard settings shell and its existing return stack.
        new SettingsScreen(activity).page(feedback ? "意见反馈" : TITLE, "");
        if (activity.privateMode) { activity.paragraph("退出隐私空间后可登录玩界账号"); return; }
        CmsAccountSession account = session(activity);
        if (account == null) return;
        CmsAccountPanel panel = new CmsAccountPanel(activity, account, activity.isTvDevice(),
                MainActivity.WHITE, MainActivity.MUTED, TvV17Theme.OPAQUE_SURFACE, TvV17Theme.FOCUS);
        panel.setProfileExtra((profile, refresh) -> new RewardVideoView(activity, account,
                profile.id, "android-mobile", CmsNoticeConfig.origin(activity), refresh));
        if (feedback) panel.openFeedbackOnArrival();
        activity.body.addView(panel, new LinearLayout.LayoutParams(-1, -2));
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
                            client, store, "android-mobile");
        }
        return session;
    }

    static CmsAppServices services(MainActivity a) {
        if (appServices == null)
            appServices = new CmsAppServices(new CmsAccountClient(CmsNoticeConfig.origin(a), null, null),
                    "android-mobile", UpdateManager.installedCode(a));
        return appServices;
    }

    static void showPublic(MainActivity a, boolean navigation) {
        if (!navigation && !NoticeScreen.isConfigured(a)) {
            new UpdateScreen(a).show();
            return;
        }
        new SettingsScreen(a).page(navigation ? "服务导航" : "软件版本", "");
        CmsPublicPanel.Navigation links = navigation ? new CmsPublicPanel.Navigation() {
            @Override public boolean supports(CmsAppServices.Destination target) {
                return target != CmsAppServices.Destination.DOWNLOADS;
            }

            @Override public void open(CmsAppServices.Destination target) {
                if (target == CmsAppServices.Destination.FEEDBACK)
                    a.open(new MainActivity.Screen(() -> show(a, true)), true);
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
