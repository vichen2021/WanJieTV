package com.pilipala.marcomovie;

import android.widget.LinearLayout;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;
import android.text.InputType;
import java.io.IOException;
import com.pilipala.wjcms.CmsAccountClient;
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

    /** 账号和反馈页在资料返回前复用同一个状态行 */
    private static void show(MainActivity activity, boolean feedback) {
        // Preserve the standard settings shell and its existing return stack.
        activity.renderPage(feedback ? "意见反馈" : TITLE, "");
        CmsAccountSession account = session(activity);
        if (account == null) return;
        if (activity.privateMode) {
            activity.body.addView(activity.text("隐私空间中不使用会员账号", 18, MainActivity.MUTED));
            return;
        }
        int generation = activity.generation;
        TextView status = activity.text("正在检查登录状态…", 18, MainActivity.WHITE);
        BrandLogoLoaderView.setInline(status, true);
        activity.body.addView(status);
        CmsAccountSession.enqueue(() -> {
            CmsAccountClient.Profile loaded = null;
            try { loaded = account.loadProfile(); } catch (IOException ignored) {}
            CmsAccountClient.Profile profile = loaded != null ? loaded : account.displayProfile();
            boolean signed = account.hasSession();
            activity.ui.post(() -> {
                if (activity.generation != generation || activity.isDestroyed()) return;
                BrandLogoLoaderView.setInline(status, false);
                if (signed) {
                    status.setText(profile == null ? "账号暂时无法连接" :
                            profile.nickName.isEmpty() ? profile.memberName : profile.nickName);
                    if (feedback) {
                        EditText content = input(activity, "请填写问题或建议", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
                        Button send = action(activity, "提交反馈");
                        send.setOnClickListener(v -> {
                            String text = content.getText().toString().trim();
                            if (text.isEmpty()) { content.requestFocus(); return; }
                            run(activity, send, status, () -> { account.feedback(text); return "反馈已提交"; }, false, false);
                        });
                    }
                    Button exit = action(activity, "退出当前账号");
                    exit.setOnClickListener(v -> run(activity, exit, status, () -> {
                        CmsAccountSession.LogoutResult out = account.logout();
                        if (!out.localErased) return "设备存储清理失败，请重试";
                        return out.serverConfirmed ? "已退出登录" : "本机已退出，服务端撤销未确认";
                    }, true, false));
                    return;
                }
                status.setText(feedback ? "请登录后提交反馈" : "账号登录或注册");
                EditText name = input(activity, "用户名（5–12 位汉字、字母、数字或下划线）",
                        InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
                EditText password = input(activity, "密码（8–64 位）",
                        InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
                Button login = action(activity, "登录");
                Button register = action(activity, "注册并登录");
                android.view.View.OnClickListener submit = v -> {
                    String user = name.getText().toString().trim();
                    String secret = password.getText().toString();
                    if (!user.matches("[\\u4e00-\\u9fa5a-zA-Z0-9_]{5,12}")) {
                        status.setText("用户名需为 5–12 位汉字、字母、数字或下划线"); name.requestFocus(); return;
                    }
                    if (secret.length() < 8 || secret.length() > 64 || secret.trim().isEmpty()) {
                        status.setText("请输入 8–64 位密码"); password.requestFocus(); return;
                    }
                    boolean creating = v == register;
                    password.setText("");
                    run(activity, login, status, () -> {
                        account.authenticate(creating, user, secret);
                        return creating ? "注册成功" : "登录成功";
                    }, true, feedback, register);
                };
                login.setOnClickListener(submit);
                register.setOnClickListener(submit);
                name.requestFocus();
            });
        });
    }

    private interface Operation { String execute() throws IOException; }

    /** 提交时只在对应按钮内等待，保留原有互斥操作 */
    private static void run(MainActivity a, Button button, TextView status, Operation task, boolean reload, boolean feedback, Button... related) {
        int generation = a.generation;
        button.setEnabled(false);
        for (Button other : related) other.setEnabled(false);
        BrandLogoLoaderView.setInline(button, true);
        CmsAccountSession.enqueue(() -> {
            try {
                String message = task.execute();
                a.ui.post(() -> {
                    if (generation != a.generation || a.isDestroyed()) return;
                    BrandLogoLoaderView.setInline(button, false);
                    if (reload) { a.toast(message); show(a, feedback); }
                    else { status.setText(message); button.setEnabled(true); }
                });
            } catch (IOException failed) {
                a.ui.post(() -> {
                    if (generation != a.generation || a.isDestroyed()) return;
                    BrandLogoLoaderView.setInline(button, false);
                    status.setText("请求失败，请检查输入或稍后重试");
                    button.setEnabled(true);
                    for (Button other : related) other.setEnabled(true);
                });
            }
        });
    }

    private static EditText input(MainActivity a, String hint, int type) {
        EditText field = new EditText(a);
        field.setHint(hint);
        field.setTextColor(MainActivity.WHITE);
        field.setHintTextColor(MainActivity.MUTED);
        field.setInputType(type);
        field.setSaveEnabled(false);
        a.body.addView(field, new LinearLayout.LayoutParams(-1, -2));
        return field;
    }

    private static Button action(MainActivity a, String text) {
        Button button = new Button(a);
        button.setText(text);
        styleAccountButton(a, button);
        a.body.addView(button);
        return button;
    }

    private static void styleAccountButton(MainActivity a, android.widget.Button button) {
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

    static CmsAccountSession session(android.content.Context activity) {
        CmsAccountClient client =
                new CmsAccountClient(CmsNoticeConfig.origin(activity), null, null);
        if (client.originKey().isEmpty()) return null;
        if (session == null || !client.originKey().equals(sessionOrigin)) {
            sessionOrigin = client.originKey();
            client.setInstallationId(com.pilipala.wjcms.TvBoxUse.installation(activity, sessionOrigin));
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

    /** 启动和手动检查使用同一台电视的系统版本及实际安装的广告构建类型。 */
    static synchronized CmsAppServices services(android.content.Context a) {
        if (appServices == null) {
            // 新系统也能安装兼容版，只有注册了直看 Activity 才标记为标准版。
            android.content.Intent direct = new android.content.Intent().setClassName(
                    a, "com.pilipala.marcomovie.TvAdPreview");
            appServices = new CmsAppServices(new CmsAccountClient(CmsNoticeConfig.origin(a), null, null),
                    "android-tv", UpdateManager.installedCode(a), android.os.Build.VERSION.SDK_INT,
                    a.getPackageManager().resolveActivity(direct, 0) != null);
        }
        return appServices;
    }

    static void showPublic(MainActivity a, boolean navigation) {
        if (!navigation) {
            new UpdateScreen(a).show();
            return;
        }
        a.renderPage("服务导航", "");
        CmsPublicPanel.Navigation links = new CmsPublicPanel.Navigation() {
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
        };
        a.body.addView(new CmsPublicPanel(a, services(a), links, null,
                MainActivity.WHITE, UpdateManager.installedVersion(a)));
    }
}
