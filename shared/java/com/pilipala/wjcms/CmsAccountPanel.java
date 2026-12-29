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

/** The native account form and profile shared by Standard and API 14 Lite. */
public final class CmsAccountPanel extends LinearLayout {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private final CmsAccountSession session;
    private final boolean remote;
    private final int primaryColor;
    private final int secondaryColor;
    private final int surfaceColor;
    private final int focusColor;
    private boolean mounted;
    private int generation;
    private boolean openFeedback;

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

    public interface ProfileExtra {
        View create(CmsAccountClient.Profile profile, Runnable refresh);
    }

    private ProfileExtra profileExtra;

    public void setProfileExtra(ProfileExtra extra) {
        profileExtra = extra;
    }

    public void openFeedbackOnArrival() {
        openFeedback = true;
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

    /** 恢复会话或完成已启用的首次注册，临时失败提供原账号重试 */
    private void restore() {
        final int request = busy("正在加载账号…");
        CmsAccountSession.enqueue(
                new Runnable() {
                    @Override
                    public void run() {
                        try {
                            final CmsAccountClient.Profile profile = session.restoreOrRegister();
                            final boolean canRetry = session.hasSession();
                            update(
                                    request,
                                    new Runnable() {
                                        @Override
                                        public void run() {
                                            if (profile != null) showArrival(profile);
                                            else if (canRetry) showRetry();
                                            else showForm(false, "", "");
                                        }
                                    });
                        } catch (IOException failure) {
                            final boolean expired = failure instanceof CmsAccountClient.Failure
                                    && ((CmsAccountClient.Failure) failure).expired;
                            update(
                                    request,
                                    new Runnable() {
                                        @Override
                                        public void run() {
                                            if (expired) showForm(false, "", "请重新登录");
                                            else showRetry();
                                        }
                                    });
                        }
                    }
                });
    }

    /** 注册、登录按本产品的用户名和密码长度校验 */
    private void showForm(final boolean register, final String username, String message) {
        removeAllViews();
        if (!message.isEmpty()) text(message, 15, secondaryColor);
        final EditText name = field("用户名", false, register ? 12 : 256);
        name.setText(username);
        final EditText password = field("密码", true, 64);
        final EditText nickname = register ? field("昵称（选填）", false, 30) : null;
        if (register) text("用户名 5–12 位，支持汉字、字母、数字和下划线。密码 8–64 位。", 14, secondaryColor);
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
                                if (register && enteredPassword.length() < 8) {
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
        CmsAccountSession.enqueue(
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
                                            showArrival(profile);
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

    private void showArrival(CmsAccountClient.Profile profile) {
        if (openFeedback) {
            openFeedback = false;
            showFeedback(profile, "", "", "");
        } else showProfile(profile);
    }

    private void showProfile(final CmsAccountClient.Profile profile) {
        showProfile(profile, "");
    }

    private void showProfile(final CmsAccountClient.Profile profile, String message) {
        removeAllViews();
        String name = profile.nickName.isEmpty() ? profile.memberName : profile.nickName;
        TextView heading = text(name, 24, primaryColor);
        heading.setTypeface(null, Typeface.BOLD);
        if (!session.accountName().isEmpty()) text("账号：" + session.accountName(), 16, secondaryColor);
        else if (!name.equals(profile.memberName)) text(profile.memberName, 16, secondaryColor);
        if (!profile.groupName.isEmpty()) text(profile.groupName, 16, secondaryColor);
        if (!profile.email.isEmpty()) text(profile.email, 16, secondaryColor);
        if (!message.isEmpty()) text(message, 15, secondaryColor);
        if (profileExtra != null) {
            if (!profile.endTime.isEmpty())
                text("会员到期时间 " + profile.endTime.replace('T', ' '), 16, secondaryColor);
            addView(
                    profileExtra.create(
                            profile,
                            new Runnable() {
                                @Override
                                public void run() {
                                    restore();
                                }
                            }));
        }
        TextView edit =
                action(
                        "编辑资料",
                        new Runnable() {
                            @Override
                            public void run() {
                                loadProfileEditor(profile);
                            }
                        });
        action(
                session.hasGeneratedCredentials() ? "设置密码" : "修改密码",
                new Runnable() {
                    @Override
                    public void run() {
                        showPassword(profile, "");
                    }
                });
        action(
                "意见反馈",
                new Runnable() {
                    @Override
                    public void run() {
                        showFeedback(profile, "", "", "");
                    }
                });
        action(
                "退出全部设备",
                new Runnable() {
                    @Override
                    public void run() {
                        confirmLogoutAll(profile);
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
        if (remote) edit.requestFocus();
    }

    private interface Work<T> {
        T run() throws IOException;
    }

    private interface Result<T> {
        void show(T result, String error);
    }

    private <T> void submit(final Work<T> work, final Result<T> result) {
        InputMethodManager keyboard =
                (InputMethodManager) getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        if (keyboard != null) keyboard.hideSoftInputFromWindow(getWindowToken(), 0);
        final int request = busy("处理中…");
        CmsAccountSession.enqueue(
                new Runnable() {
                    @Override
                    public void run() {
                        try {
                            final T value = work.run();
                            update(
                                    request,
                                    new Runnable() {
                                        @Override
                                        public void run() {
                                            result.show(value, "");
                                        }
                                    });
                        } catch (final IOException failure) {
                            update(
                                    request,
                                    new Runnable() {
                                        @Override
                                        public void run() {
                                            if (failure instanceof CmsAccountClient.Failure
                                                    && ((CmsAccountClient.Failure) failure)
                                                            .expired) {
                                                showForm(false, "", "会话已失效，请重新登录");
                                                return;
                                            }
                                            boolean rejected =
                                                    failure instanceof CmsAccountClient.Failure
                                                            && ((CmsAccountClient.Failure) failure)
                                                                    .rejected;
                                            result.show(
                                                    null, rejected ? "请检查输入后重试" : "暂时无法连接账号服务，请重试");
                                        }
                                    });
                        }
                    }
                });
    }

    private void loadProfileEditor(final CmsAccountClient.Profile previous) {
        submit(
                new Work<CmsAccountClient.Profile>() {
                    @Override
                    public CmsAccountClient.Profile run() throws IOException {
                        return session.loadMemberProfile();
                    }
                },
                new Result<CmsAccountClient.Profile>() {
                    @Override
                    public void show(CmsAccountClient.Profile profile, String error) {
                        if (profile == null) showProfile(previous, error);
                        else
                            showProfileEditor(
                                    profile, profile.nickName, profile.portrait, profile.email, "");
                    }
                });
    }

    /** 资料表单保留服务端返回的完整资料 */
    private void showProfileEditor(
            final CmsAccountClient.Profile profile,
            String nickname,
            String portrait,
            String email,
            String error) {
        removeAllViews();
        text("编辑资料", 22, primaryColor);
        if (!error.isEmpty()) text(error, 15, secondaryColor);
        final EditText name = field("昵称", false, 30);
        final EditText avatar = field("头像地址", false, 512);
        final EditText mail = field("邮箱", false, 128);
        name.setText(nickname);
        avatar.setText(portrait);
        mail.setText(email);
        TextView save =
                action(
                        "保存资料",
                        new Runnable() {
                            @Override
                            public void run() {
                                final String newName = name.getText().toString().trim();
                                final String newPortrait = avatar.getText().toString().trim();
                                final String newEmail = mail.getText().toString().trim();
                                if (newName.isEmpty()) {
                                    name.setError("请输入昵称");
                                    return;
                                }
                                if (!newEmail.isEmpty()
                                        && !android.util.Patterns.EMAIL_ADDRESS
                                                .matcher(newEmail)
                                                .matches()) {
                                    mail.setError("请输入有效邮箱");
                                    mail.requestFocus();
                                    return;
                                }
                                submit(
                                        new Work<Void>() {
                                            @Override
                                            public Void run() throws IOException {
                                                session.updateProfile(
                                                        newName, newPortrait, newEmail);
                                                return null;
                                            }
                                        },
                                        new Result<Void>() {
                                            @Override
                                            public void show(Void ignored, String error) {
                                                if (!error.isEmpty())
                                                    showProfileEditor(
                                                            profile,
                                                            newName,
                                                            newPortrait,
                                                            newEmail,
                                                            error);
                                                else refreshSavedProfile(profile);
                                            }
                                        });
                            }
                        });
        backToProfile(profile);
        if (remote) save.requestFocus();
    }

    private void refreshSavedProfile(final CmsAccountClient.Profile previous) {
        submit(
                new Work<CmsAccountClient.Profile>() {
                    @Override
                    public CmsAccountClient.Profile run() throws IOException {
                        return session.loadMemberProfile();
                    }
                },
                new Result<CmsAccountClient.Profile>() {
                    @Override
                    public void show(CmsAccountClient.Profile current, String error) {
                        if (current == null) showProfile(previous, "已保存资料，暂无法重新读取");
                        else showProfile(current, "资料已保存");
                    }
                });
    }

    /** 确认两次输入一致后向服务端提交新密码 */
    private void showPassword(final CmsAccountClient.Profile profile, String error) {
        final String username = session.accountName();
        removeAllViews();
        text(session.hasGeneratedCredentials() ? "设置密码" : "修改密码", 22, primaryColor);
        if (!error.isEmpty()) text(error, 15, secondaryColor);
        final EditText old = field("原密码", true, 64);
        // 自动账号的原密码由加密会话保管，用户只需要设置自己的新密码。
        if (session.hasGeneratedCredentials()) old.setVisibility(GONE);
        final EditText changed = field("新密码", true, 64);
        final EditText confirm = field("确认新密码", true, 64);
        text("新密码 8–64 位。", 14, secondaryColor);
        TextView save =
                action(
                        "保存密码",
                        new Runnable() {
                            @Override
                            public void run() {
                                final String oldValue = old.getText().toString();
                                final String changedValue = changed.getText().toString();
                                final String confirmValue = confirm.getText().toString();
                                if (!session.hasGeneratedCredentials() && oldValue.isEmpty()) {
                                    old.setError("请输入原密码");
                                    old.requestFocus();
                                    return;
                                }
                                if (changedValue.length() < 8) {
                                    changed.setError("新密码格式不符合要求");
                                    changed.requestFocus();
                                    return;
                                }
                                if (!changedValue.equals(confirmValue)) {
                                    confirm.setError("两次输入的密码不一致");
                                    confirm.requestFocus();
                                    return;
                                }
                                old.setText("");
                                changed.setText("");
                                confirm.setText("");
                                submit(
                                        new Work<Void>() {
                                            @Override
                                            public Void run() throws IOException {
                                                session.changePassword(oldValue, changedValue);
                                                return null;
                                            }
                                        },
                                        new Result<Void>() {
                                            @Override
                                            public void show(Void ignored, String error) {
                                                if (error.isEmpty())
                                                    showForm(false, username, "密码已更新，请使用新密码登录");
                                                else showPassword(profile, error);
                                            }
                                        });
                            }
                        });
        backToProfile(profile);
        if (remote) save.requestFocus();
    }

    /** 仅展示产品反馈接口支持的字段 */
    private void showFeedback(
            final CmsAccountClient.Profile profile,
            String typeValue,
            String contentValue,
            String error) {
        removeAllViews();
        text("意见反馈", 22, primaryColor);
        if (!error.isEmpty()) text(error, 15, secondaryColor);
        final EditText type = field("反馈标题（选填）", false, 40);
        final EditText content = field("反馈内容（10–1000 字符）", false, 1000);
        content.setSingleLine(false);
        content.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        content.setMinLines(3);
        type.setText(typeValue);
        content.setText(contentValue);
        TextView send =
                action(
                        "提交反馈",
                        new Runnable() {
                            @Override
                            public void run() {
                                final String kind = type.getText().toString().trim();
                                final String detail = content.getText().toString().trim();
                                if (detail.length() < 10) {
                                    content.setError("请输入至少 10 个字符");
                                    content.requestFocus();
                                    return;
                                }
                                submit(
                                        new Work<Void>() {
                                            @Override
                                            public Void run() throws IOException {
                                                session.feedback(kind, detail);
                                                return null;
                                            }
                                        },
                                        new Result<Void>() {
                                            @Override
                                            public void show(Void ignored, String error) {
                                                if (error.isEmpty()) showProfile(profile, "反馈已提交");
                                                else showFeedback(profile, kind, detail, error);
                                            }
                                        });
                            }
                        });
        backToProfile(profile);
        if (remote) send.requestFocus();
    }

    private void backToProfile(final CmsAccountClient.Profile profile) {
        action(
                "返回账号",
                new Runnable() {
                    @Override
                    public void run() {
                        showProfile(profile);
                    }
                });
    }

    private void confirmLogoutAll(final CmsAccountClient.Profile profile) {
        new AlertDialog.Builder(getContext())
                .setTitle("退出全部设备？")
                .setMessage("此账号当前登录的所有设备都需要重新登录。")
                .setNegativeButton("取消", null)
                .setPositiveButton(
                        "全部退出",
                        new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface dialog, int which) {
                                submit(
                                        new Work<Boolean>() {
                                            @Override
                                            public Boolean run() throws IOException {
                                                return session.logoutAll();
                                            }
                                        },
                                        new Result<Boolean>() {
                                            @Override
                                            public void show(Boolean erased, String error) {
                                                if (erased == null) showProfile(profile, error);
                                                else showLogoutResult(erased, true);
                                            }
                                        });
                            }
                        })
                .show();
    }

    /** 网络失败保留重试；尚未登录时也可主动使用已有账号 */
    private void showRetry() {
        removeAllViews();
        String previous = session.offlineDisplayName();
        if (!previous.isEmpty()) text("上次登录：" + previous, 18, primaryColor);
        text("暂时无法加载，请稍后重试", 16, secondaryColor);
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
                session.hasSession() ? "退出登录" : "使用已有账号",
                new Runnable() {
                    @Override
                    public void run() {
                        if (session.hasSession()) confirmLogout();
                        else showForm(false, "", "");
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
        CmsAccountSession.enqueue(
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
                                CmsAccountSession.enqueue(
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

    /** 账号请求共用加载状态，切换到表单或结果页时随行移除 */
    private int busy(String message) {
        removeAllViews();
        TextView waiting = text(message, 16, secondaryColor);
        if (getContext() instanceof CmsLoadingHost) ((CmsLoadingHost) getContext()).showLoading(waiting);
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
