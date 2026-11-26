package com.pilipala.marcomovie.lite;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.widget.LinearLayout;
import com.pilipala.wjcms.CmsAccountClient;
import com.pilipala.wjcms.CmsAccountPanel;
import com.pilipala.wjcms.CmsAccountSession;
import com.pilipala.wjcms.CmsEncryptedAccountStore;
import com.pilipala.wjcms.CmsNoticeClient;
import com.pilipala.wjcms.CmsNoticeConfig;
import com.pilipala.wjcms.CmsAppServices;
import com.pilipala.wjcms.CmsPublicPanel;
import java.io.IOException;
import javax.net.ssl.HttpsURLConnection;

final class LiteCmsAccountScreen {
    private static CmsAccountSession session;
    private static CmsAppServices appServices;

    private LiteCmsAccountScreen() {}

    static void show(LiteActivity activity) {
        show(activity, false);
    }

    private static CmsAccountClient client(LiteActivity activity) {
        return new CmsAccountClient(CmsNoticeConfig.origin(activity),
                new CmsNoticeClient.ConnectionConfigurer() {
                    @Override public void configure(HttpsURLConnection connection) throws IOException {
                        NetworkTls.configure(connection);
                    }
                }, null);
    }

    static CmsAccountSession session(LiteActivity activity) {
        final Context context = activity.getApplicationContext();
        CmsAccountClient client = client(activity);
        if (client.originKey().isEmpty()) return null;
        if (session == null) {
            // Lite's existing software encryption protects values stored in app preferences.
            session =
                    new CmsAccountSession(
                            client,
                            new CmsEncryptedAccountStore(
                                    context,
                                    client.originKey(),
                                    new CmsEncryptedAccountStore.Cipher() {
                                        public String encrypt(String value) throws Exception {
                                            return SecureStorage.encrypt(context, value);
                                        }

                                        public String decrypt(String value) throws Exception {
                                            return SecureStorage.decrypt(context, value);
                                        }
                                    }),
                            "android-lite");
        }
        return session;
    }

    static void show(LiteActivity activity, boolean feedback) {
        CmsAccountSession account = session(activity);
        if (account == null) return;
        activity.base(feedback ? "意见反馈" : "玩界账号", false);
        activity.inDetail = false;
        activity.accountVisible = true;
        activity.status.setVisibility(android.view.View.GONE);
        CmsAccountPanel panel = new CmsAccountPanel(
                        activity,
                        account,
                        activity.isTvOrLandscape(),
                        LiteActivity.COLOR_TEXT,
                        LiteActivity.COLOR_MUTED,
                        LiteActivity.COLOR_CARD,
                        LiteActivity.COLOR_FOCUS);
        if (feedback) panel.openFeedbackOnArrival();
        activity.page.addView(panel, new LinearLayout.LayoutParams(-1, -2));
    }

    static CmsAppServices services(LiteActivity a) {
        if (appServices == null) {
            PackageInfo app = packageInfo(a);
            appServices = new CmsAppServices(client(a), "android-lite", app == null ? 0 : app.versionCode);
        }
        return appServices;
    }

    private static PackageInfo packageInfo(LiteActivity a) {
        try { return a.getPackageManager().getPackageInfo(a.getPackageName(), 0); }
        catch (android.content.pm.PackageManager.NameNotFoundException missing) { return null; }
    }

    static void showPublic(final LiteActivity a, boolean navigation) {
        a.base(navigation ? "服务导航" : "软件版本", false);
        a.status.setVisibility(android.view.View.GONE);
        CmsPublicPanel.Navigation links = navigation ? new CmsPublicPanel.Navigation() {
            @Override public boolean supports(CmsAppServices.Destination target) {
                return target != CmsAppServices.Destination.DOWNLOADS;
            }

            @Override public void open(CmsAppServices.Destination target) {
                if (target == CmsAppServices.Destination.FEEDBACK) show(a, true);
                if (target == CmsAppServices.Destination.ACCOUNT) show(a);
                if (target == CmsAppServices.Destination.NOTICES) new LiteNoticeScreen(a).show();
                if (target == CmsAppServices.Destination.VERSION) showPublic(a, false);
                if (target == CmsAppServices.Destination.FAVORITE) a.favoritesPage();
                if (target == CmsAppServices.Destination.HISTORY) a.historyPage();
            }
        } : null;
        PackageInfo app = packageInfo(a);
        a.page.addView(new CmsPublicPanel(a, services(a), links, null, LiteActivity.COLOR_TEXT,
                app == null ? "" : app.versionName));
    }
}
