package com.pilipala.marcomovie;

import android.widget.LinearLayout;
import com.pilipala.wjcms.CmsAccountClient;
import com.pilipala.wjcms.CmsAccountPanel;
import com.pilipala.wjcms.CmsAccountSession;
import com.pilipala.wjcms.CmsEncryptedAccountStore;
import com.pilipala.wjcms.CmsNoticeConfig;
import com.pilipala.wjcms.CmsAppServices;
import com.pilipala.wjcms.CmsPublicPanel;

final class CmsAccountScreen {
    private static CmsAccountSession session;
    private static CmsAppServices appServices;
    static final String PLATFORM = "android-mobile";
    private static final String TITLE = "星汇账号";

    private CmsAccountScreen() {}

    static void open(MainActivity activity) {
        activity.open(new MainActivity.Screen(() -> show(activity)), true);
    }

    static void show(MainActivity activity) {
        show(activity, false);
    }

    /** 产品反馈复用账号面板，不去上游社交或捐赠页面 */
    static void openFeedback(MainActivity a) {
        a.open(new MainActivity.Screen(() -> show(a, true)), true);
    }

    /** 在原设置导航栈中显示手机账号或反馈 */
    private static void show(MainActivity activity, boolean feedback) {
        new SettingsScreen(activity).page(feedback ? "意见反馈" : TITLE, "", MobileTheme.of(activity));
        if (activity.privateMode) { activity.paragraph("退出隐私空间后可登录星汇账号"); return; }
        CmsAccountSession account = session(activity);
        if (account == null) { activity.paragraph("暂时无法加载，请稍后重试"); return; }
        // 本端未开通正式激励视频，不挂载旧微信奖励入口。
        MobileTheme.Palette palette = MobileTheme.of(activity);
        CmsAccountPanel panel = new CmsAccountPanel(activity, account, false,
                palette.textPrimary, palette.textSecondary, palette.bgSheet, palette.accent);
        panel.setBackgroundColor(palette.bgSheet);
        if (feedback) panel.openFeedbackOnArrival();
        activity.body.addView(panel, new LinearLayout.LayoutParams(-1, -2));
    }

    /** 仅在已识别的非隐私产品包创建或复用账号会话 */
    static CmsAccountSession session(MainActivity activity) {
        if (!activity.cmsConfigured || activity.privateMode) return null;
        if (session != null) return session; // 产品地址来自当前安装包的只读资源。
        CmsAccountClient client =
                new CmsAccountClient(CmsNoticeConfig.origin(activity), null, null);
        if (client.originKey().isEmpty()) return null;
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
                        client, store, PLATFORM, true);
        return session;
    }

    /** 启动时自动恢复或注册账号，完成后刷新仍在展示的个人页面 */
    static void start(MainActivity a) {
        CmsAccountSession account = session(a);
        if (account == null) return;
        CmsAccountSession.enqueue(() -> {
            try { account.restoreOrRegister(); }
            catch (java.io.IOException unavailable) {
                // 离线不阻塞首页，账号页继续使用同一待注册记录重试。
            }
            a.ui.post(() -> {
                if (a.isFinishing() || a.isDestroyed() || a.privateMode || a.switchingPrivacy) return;
                if (a.current != null && a.current.home && a.mobileShell != null
                        && (MobileRootShell.activeTab == MobileRootShell.TAB_LIBRARY
                                || MobileRootShell.activeTab == MobileRootShell.TAB_SETTINGS)) a.refresh();
            });
        });
    }

    /** 产品设备启动、版本和片库使用同一个手机发行键 */
    static CmsAppServices services(MainActivity a) {
        if (appServices == null)
            appServices = new CmsAppServices(new CmsAccountClient(CmsNoticeConfig.origin(a), null, null),
                    PLATFORM, UpdateManager.installedCode(a));
        return appServices;
    }

    /** 产品版只展示共享层校验后的导航和版本，不挂接通用版安装器 */
    static void showPublic(MainActivity a, boolean navigation) {
        if (!navigation && !a.cmsOriginSupplied) {
            new UpdateScreen(a).show();
            return;
        }
        new SettingsScreen(a).page(navigation ? "服务导航" : "软件版本", "", MobileTheme.of(a));
        if (!a.cmsConfigured || a.privateMode) {
            a.paragraph(a.privateMode ? "退出隐私空间后可查看" : "暂时无法加载，请稍后重试");
            return;
        }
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
        MobileTheme.Palette palette = MobileTheme.of(a);
        CmsPublicPanel panel = new CmsPublicPanel(a, services(a), links, null,
                palette.textPrimary, UpdateManager.installedVersion(a));
        panel.setBackgroundColor(palette.bgSheet);
        a.body.addView(panel);
    }
}
