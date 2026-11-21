package com.pilipala.marcomovie;

import android.widget.LinearLayout;
import com.pilipala.wjcms.CmsAccountClient;
import com.pilipala.wjcms.CmsAccountPanel;
import com.pilipala.wjcms.CmsAccountSession;
import com.pilipala.wjcms.CmsEncryptedAccountStore;
import com.pilipala.wjcms.CmsNoticeConfig;

final class CmsAccountScreen {
    private static CmsAccountSession session;
    private static final String TITLE = "玩界账号";

    private CmsAccountScreen() {}

    static void open(MainActivity activity) {
        activity.open(new MainActivity.Screen(() -> show(activity)), true);
    }

    static void show(MainActivity activity) {
        // Preserve the standard settings shell and its existing return stack.
        new SettingsScreen(activity).page(TITLE, "");
        CmsAccountClient client =
                new CmsAccountClient(CmsNoticeConfig.origin(activity), null, null);
        if (client.originKey().isEmpty()) return;
        if (session == null) {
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
                            client, store, activity.isTvDevice() ? "android-tv" : "android-mobile");
        }
        CmsAccountPanel panel =
                new CmsAccountPanel(
                        activity,
                        session,
                        activity.isTvDevice(),
                        MainActivity.WHITE,
                        MainActivity.MUTED,
                        TvV17Theme.OPAQUE_SURFACE,
                        TvV17Theme.FOCUS);
        activity.body.addView(panel, new LinearLayout.LayoutParams(-1, -2));
    }
}
