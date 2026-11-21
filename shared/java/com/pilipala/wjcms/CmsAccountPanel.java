package com.pilipala.wjcms;

import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** The native account form and profile shared by Standard and API 14 Lite. */
public final class CmsAccountPanel extends LinearLayout {
    private static final ExecutorService ACCOUNT_WORKER = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private final CmsAccountSession session;
    private final boolean remote;
    private final int primaryColor;
    private final int secondaryColor;
    private final int surfaceColor;
    private final int focusColor;
    private boolean mounted;
    private int generation;

    public CmsAccountPanel(
            Context context,
            CmsAccountSession session,
            boolean remote,
            int primary,
            int secondary,
            int surface,
            int focus) {
        super(context);
        this.session = session;
        this.remote = remote;
        primaryColor = primary;
        secondaryColor = secondary;
        surfaceColor = surface;
        focusColor = focus;
        setOrientation(VERTICAL);
        setSaveFromParentEnabled(false);
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        mounted = true;
        restore();
    }

    @Override
    protected void onDetachedFromWindow() {
        mounted = false;
        generation++;
        removeAllViews();
        super.onDetachedFromWindow();
    }

    private void restore() {
        final int request = busy("正在加载账号…");
        ACCOUNT_WORKER.execute(
                new Runnable() {
                    @Override
                    public void run() {
                        try {
                            final CmsAccountClient.Profile profile = session.loadProfile();
                            final boolean canRetry = session.hasSession();
                            update(
                                    request,
                                    new Runnable() {
                                        @Override
                                        public void run() {
                                            if (profile != null) showProfile(profile);
                                            else if (canRetry) showRetry();
                                            else showForm(false, "", "");
                                        }
                                    });
                        } catch (IOException failure) {
                            update(
                                    request,
                                    new Runnable() {
                                        @Override
                                        public void run() {
                                            showForm(false, "", "会话已失效，请重新登录");
                                        }
                                    });
                        }
                    }
                });
    }

    private void showForm(final boolean register, final String username, String message) {
        removeAllViews();
        if (!message.isEmpty()) text(message, 15, secondaryColor);
        final EditText name = field("用户名", false, register ? 12 : 256);
        name.setText(username);
        final EditText password = field("密码", true, register ? 18 : 256);
        final EditText nickname = register ? field("昵称（选填）", false, 30) : null;
        if (register) text("用户名 5–12 位，支持汉字、字母、数字和下划线。密码 6–18 位，支持字母、数字和下划线。", 14, secondaryColor);
        TextView submit =
                action(
                        register ? "注册" : "登录",
                        new Runnable() {
                            @Override
                            public void run() {
                                String enteredName = name.getText().toString().trim();
                                String enteredPassword = password.getText().toString();
                                if (enteredName.isEmpty()) {
                                    name.setError("请输入用户名");
                                    name.requestFocus();
                                    return;
                                }
                                if (enteredPassword.isEmpty()) {
                                    password.setError("请输入密码");
                                    password.requestFocus();
                                    return;
                                }
                                if (register
                                        && !enteredName.matches(
                                                "[\\u4e00-\\u9fa5a-zA-Z0-9_]{5,12}")) {
                                    name.setError("用户名格式不符合要求");
                                    name.requestFocus();
                                    return;
                                }
                                if (register && !enteredPassword.matches("[a-zA-Z0-9_]{6,18}")) {
                                    password.setError("密码格式不符合要求");
                                    password.requestFocus();
                                    return;
                                }
                                String enteredNickname =
                                        nickname == null
                                                ? ""
                                                : nickname.getText().toString().trim();
                                password.setText("");
                                InputMethodManager keyboard =
                                        (InputMethodManager)
                                                getContext()
                                                        .getSystemService(
                                                                Context.INPUT_METHOD_SERVICE);
                                if (keyboard != null)
                                    keyboard.hideSoftInputFromWindow(getWindowToken(), 0);
                                authenticate(
                                        register, enteredName, enteredPassword, enteredNickname);
                            }
                        });
        action(
                register ? "返回登录" : "创建账号",
                new Runnable() {
                    @Override
                    public void run() {
                        showForm(!register, name.getText().toString().trim(), "");
                    }
                });
        if (remote) submit.requestFocus();
    }

    private void authenticate(
            final boolean register,
            final String username,
            final String password,
            final String nickname) {
        final int request = busy(register ? "正在注册…" : "正在登录…");
        ACCOUNT_WORKER.execute(
                new Runnable() {
                    @Override
                    public void run() {
                        try {
                            final CmsAccountClient.Profile profile =
                                    session.authenticate(register, username, password, nickname);
                            update(
                                    request,
                                    new Runnable() {
                                        @Override
                                        public void run() {
                                            showProfile(profile);
                                        }
                                    });
                        } catch (final IOException failure) {
                            update(
                                    request,
                                    new Runnable() {
                                        @Override
                                        public void run() {
                                            boolean rejected =
                                                    failure instanceof CmsAccountClient.Failure
                                                            && ((CmsAccountClient.Failure) failure)
                                                                    .rejected;
                                            String message =
                                                    rejected
                                                            ? (register
                                                                    ? "注册未成功，请检查注册信息"
                                                                    : "登录未成功，请检查账号和密码")
                                                            : "暂时无法连接账号服务，请重试";
                                            showForm(register, username, message);
                                        }
                                    });
                        }
                    }
                });
    }

    private void showProfile(CmsAccountClient.Profile profile) {
        removeAllViews();
        String name = profile.nickName.isEmpty() ? profile.memberName : profile.nickName;
        TextView heading = text(name, 24, primaryColor);
        heading.setTypeface(null, Typeface.BOLD);
        if (!name.equals(profile.memberName)) text(profile.memberName, 16, secondaryColor);
        if (!profile.groupName.isEmpty()) text(profile.groupName, 16, secondaryColor);
        TextView signOut =
                action(
                        "退出登录",
                        new Runnable() {
                            @Override
                            public void run() {
                                confirmLogout();
                            }
                        });
        if (remote) signOut.requestFocus();
    }

    private void showRetry() {
        removeAllViews();
        text("暂时无法连接账号服务", 16, secondaryColor);
        TextView retry =
                action(
                        "重试",
                        new Runnable() {
                            @Override
                            public void run() {
                                restore();
                            }
                        });
        action(
                "退出登录",
                new Runnable() {
                    @Override
                    public void run() {
                        confirmLogout();
                    }
                });
        if (remote) retry.requestFocus();
    }

    private void confirmLogout() {
        new AlertDialog.Builder(getContext())
                .setTitle("退出登录？")
                .setNegativeButton("取消", null)
                .setPositiveButton(
                        "退出登录",
                        new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface dialog, int which) {
                                logout();
                            }
                        })
                .show();
    }

    private void logout() {
        final int request = busy("正在退出…");
        ACCOUNT_WORKER.execute(
                new Runnable() {
                    @Override
                    public void run() {
                        final CmsAccountSession.LogoutResult result = session.logout();
                        update(
                                request,
                                new Runnable() {
                                    @Override
                                    public void run() {
                                        showLogoutResult(
                                                result.localErased, result.serverConfirmed);
                                    }
                                });
                    }
                });
    }

    private void showLogoutResult(boolean localErased, final boolean serverConfirmed) {
        if (localErased) {
            showForm(false, "", serverConfirmed ? "" : "已退出本机，暂未确认服务器退出");
            return;
        }
        removeAllViews();
        text("未能清除本机登录信息", 16, secondaryColor);
        TextView retry =
                action(
                        "重试清除",
                        new Runnable() {
                            @Override
                            public void run() {
                                final int request = busy("正在清除登录信息…");
                                ACCOUNT_WORKER.execute(
                                        new Runnable() {
                                            @Override
                                            public void run() {
                                                final boolean erased = session.eraseSavedSession();
                                                update(
                                                        request,
                                                        new Runnable() {
                                                            @Override
                                                            public void run() {
                                                                showLogoutResult(
                                                                        erased, serverConfirmed);
                                                            }
                                                        });
                                            }
                                        });
                            }
                        });
        if (remote) retry.requestFocus();
    }

    private int busy(String message) {
        removeAllViews();
        text(message, 16, secondaryColor);
        return ++generation;
    }

    private void update(final int request, final Runnable render) {
        MAIN.post(
                new Runnable() {
                    @Override
                    public void run() {
                        if (mounted && request == generation) render.run();
                    }
                });
    }

    private EditText field(String label, boolean secret, int maxLength) {
        EditText field = new EditText(getContext());
        field.setSingleLine(true);
        field.setHint(label);
        field.setContentDescription(label);
        field.setTextColor(primaryColor);
        field.setHintTextColor(secondaryColor);
        field.setTextSize(17);
        field.setPadding(dp(14), dp(8), dp(14), dp(8));
        field.setMinHeight(dp(remote ? 54 : 48));
        field.setSaveEnabled(false);
        field.setFilters(new InputFilter[] {new InputFilter.LengthFilter(maxLength)});
        field.setInputType(
                InputType.TYPE_CLASS_TEXT
                        | (secret
                                ? InputType.TYPE_TEXT_VARIATION_PASSWORD
                                : InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS));
        field.setBackgroundDrawable(background(false));
        addRow(field);
        return field;
    }

    private TextView action(String label, final Runnable click) {
        TextView button = new android.widget.Button(getContext());
        button.setAllCaps(false);
        button.setText(label);
        button.setGravity(Gravity.CENTER);
        button.setTextColor(primaryColor);
        button.setTextSize(17);
        button.setMinHeight(dp(remote ? 54 : 48));
        button.setPadding(dp(12), dp(8), dp(12), dp(8));
        button.setBackgroundDrawable(background(true));
        button.setFocusable(true);
        button.setFocusableInTouchMode(remote);
        button.setOnClickListener(
                new OnClickListener() {
                    @Override
                    public void onClick(View view) {
                        click.run();
                    }
                });
        addRow(button);
        return button;
    }

    private TextView text(String value, int size, int color) {
        TextView view = new TextView(getContext());
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setAutoLinkMask(0);
        view.setLinksClickable(false);
        addRow(view);
        return view;
    }

    private void addRow(View view) {
        LayoutParams size = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        size.bottomMargin = dp(12);
        addView(view, size);
    }

    private StateListDrawable background(boolean button) {
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[] {android.R.attr.state_focused}, shape(focusColor, dp(2)));
        if (button)
            states.addState(new int[] {android.R.attr.state_pressed}, shape(focusColor, dp(2)));
        states.addState(new int[0], shape(secondaryColor, dp(1)));
        return states;
    }

    private GradientDrawable shape(int border, int width) {
        GradientDrawable background = new GradientDrawable();
        background.setColor(surfaceColor);
        background.setCornerRadius(dp(12));
        background.setStroke(width, border);
        return background;
    }

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
