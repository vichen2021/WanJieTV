package com.pilipala.marcomovie.lite;

import android.content.Context;
import android.widget.LinearLayout;
import com.pilipala.wjcms.CmsAccountClient;
import com.pilipala.wjcms.CmsAccountPanel;
import com.pilipala.wjcms.CmsAccountSession;
import com.pilipala.wjcms.CmsEncryptedAccountStore;
import com.pilipala.wjcms.CmsNoticeClient;
import com.pilipala.wjcms.CmsNoticeConfig;
import java.io.IOException;
import javax.net.ssl.HttpsURLConnection;

final class LiteCmsAccountScreen {
    private static CmsAccountSession session;

    private LiteCmsAccountScreen() {}

    static void show(LiteActivity activity) {
        final Context context = activity.getApplicationContext();
        CmsAccountClient client =
                new CmsAccountClient(
                        CmsNoticeConfig.origin(activity),
                        new CmsNoticeClient.ConnectionConfigurer() {
                            @Override
                            public void configure(HttpsURLConnection connection)
                                    throws IOException {
                                NetworkTls.configure(connection);
                            }
                        },
                        null);
        if (client.originKey().isEmpty()) return;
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
        activity.base("玩界账号", false);
        activity.inDetail = false;
        activity.accountVisible = true;
        activity.status.setVisibility(android.view.View.GONE);
        activity.page.addView(
                new CmsAccountPanel(
                        activity,
                        session,
                        activity.isTvOrLandscape(),
                        LiteActivity.COLOR_TEXT,
                        LiteActivity.COLOR_MUTED,
                        LiteActivity.COLOR_CARD,
                        LiteActivity.COLOR_FOCUS),
                new LinearLayout.LayoutParams(-1, -2));
    }
}
