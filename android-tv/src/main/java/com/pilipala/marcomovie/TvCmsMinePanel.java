package com.pilipala.marcomovie;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.text.TextUtils;
import com.pilipala.wjcms.*;
import java.io.IOException;

/** TV-only Mine dashboard; account state remains scoped to this attached page. */
final class TvCmsMinePanel extends LinearLayout {
    private static final int TEXT = 0xfff5f4f1;
    private static final int MUTED = 0xffbdbab6;
    private static final int SURFACE = 0xff242426;
    private final MainActivity a;
    private final CmsAccountSession session;
    private final TextView name, accountHint, accountLabel, favoriteHint, historyHint;
    private int ticket;

    TvCmsMinePanel(MainActivity activity) {
        super(activity);
        a = activity;
        session = CmsAccountScreen.session(a);
        setOrientation(VERTICAL);
        setClipChildren(false);
        TextView heading = text("我的", 28, TEXT);
        heading.setTypeface(null, Typeface.BOLD);
        a.addTvBackHeading(this, heading, a::onBackPressed);
        gap(this, 14);

        LinearLayout profile = row();
        profile.setPadding(dp(20), dp(16), dp(22), dp(16));
        profile.setBackground(surface(SURFACE, false, 12));
        Glyph avatar = new Glyph(0, 0xffd4c9b5);
        avatar.setBackground(TvV17Surface.rounded(0xff393739, dp(30), 0, 0));
        profile.addView(avatar, new LayoutParams(dp(56), dp(56)));
        LinearLayout identity = column();
        accountLabel = text("星汇账号", 12, 0xffc8bda9);
        name = text("正在加载账号", 24, TEXT);
        name.setTypeface(null, Typeface.BOLD);
        accountHint = text("正在获取账号信息", 12, MUTED);
        identity.addView(accountLabel);
        gap(identity, 5);
        identity.addView(name);
        gap(identity, 7);
        identity.addView(accountHint);
        LayoutParams identitySize = new LayoutParams(0, -2, 1);
        identitySize.leftMargin = dp(17);
        identitySize.rightMargin = dp(18);
        profile.addView(identity, identitySize);
        TextView account = text("进入账号资料  ›", 15, 0xff242321);
        account.setTypeface(null, Typeface.BOLD);
        account.setGravity(Gravity.CENTER);
        focus(account, 0xfff7f5ee, 26, () -> CmsAccountScreen.open(a));
        profile.addView(account, new LayoutParams(dp(146), dp(46)));
        addView(profile, new LayoutParams(-1, dp(106)));

        sectionTitle("我的片单", 22);
        LinearLayout library = row();
        favoriteHint = libraryCard(library, "我的收藏", "正在加载收藏", 1, 0xff352f2b, 0xffbea382, this::openFavorites, true);
        historyHint = libraryCard(library, "观看历史", "正在加载观看记录", 2, 0xff282c31, 0xffa4b6c3, this::openHistory, false);
        addView(library);
        LinearLayout local = row();
        service(local, "本机收藏", "外部片源 · 仅此设备", () ->
                a.open(new MainActivity.Screen(() -> new FavoritesScreen(a).showLocal()), true), true);
        service(local, "本机历史", "外部片源 · 仅此设备", () ->
                a.open(new MainActivity.Screen(() -> CatalogScreen.historyPage(a)), true), false);
        addView(local);

        sectionTitle("服务与设置", 26);
        LinearLayout services = row();
        service(services, "账号数据", "资料与在线记录", () -> CmsAccountScreen.open(a), true);
        service(services, "网盘与账号", "管理网盘登录", () -> AccountPanel.show(a, null), true);
        service(services, "内容服务", "服务导航",
                () -> a.open(new MainActivity.Screen(() -> CmsAccountScreen.showPublic(a, true)), true), true);
        service(services, "应用公告", "最新消息", () -> new NoticeScreen(a).open(), true);
        service(services, "系统设置", "外观与播放", () -> a.open(new MainActivity.Screen(a::settings), true), true);
        service(services, "意见反馈", "问题与建议", () -> CmsAccountScreen.openFeedback(a), false);
        addView(services);

        // Keep existing device utilities accessible below the prototype's primary sections.
        sectionTitle("设备与隐私", 24);
        LinearLayout tools = row();
        service(tools, "移动硬盘", "本地媒体", () -> a.open(new MainActivity.Screen(() -> new TvLocalDriveScreen(a).show()), true), true);
        service(tools, "无线投屏", "投屏管理", () -> a.open(new MainActivity.Screen(a::castScreen), true), true);
        service(tools, "蜘蛛网关", "网关管理", () -> SpiderGatewayDialog.show(a), true);
        service(tools, a.privateMode ? "退出隐私" : "隐私空间", "独立空间", () -> PrivacySpace.openTv(a), false);
        addView(tools);
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        final int request = ++ticket;
        if (a.privateMode) { guest("隐私空间", "此空间不展示账号收藏和观看记录。"); return; }
        if (session == null) { guest("账号暂不可用", "请稍后进入账号资料重试。"); return; }
        CmsAccountSession.enqueue(() -> {
            try {
                boolean signed = session.hasSession();
                CmsAccountClient.Profile profile = signed ? session.loadProfile() : null;
                a.ui.post(() -> {
                    if (!current(request)) return;
                    if (profile == null) {
                        guest(signed ? "账号暂不可用" : "登录星汇账号",
                                signed ? "重新登录后，即可同步收藏和观看记录。" : "登录后，即可同步收藏和观看记录。");
                    } else if (profile.id.equals(session.verifiedMemberId())) {
                        name.setText(profile.nickName.isEmpty() ? profile.memberName : profile.nickName);
                        accountLabel.setText("星汇账号" + (profile.groupName.isEmpty() ? "" : " · " + profile.groupName));
                        accountHint.setText(profile.memberName + " · 收藏与观看记录随账号同步");
                    }
                });
                if (profile != null) {
                    loadCount(false, request, profile.id);
                    loadCount(true, request, profile.id);
                }
            } catch (IOException failure) {
                a.ui.post(() -> { if (current(request)) guest("账号暂不可用", "重新登录后，即可同步收藏和观看记录。"); });
            }
        });
    }

    @Override protected void onDetachedFromWindow() {
        ticket++;
        super.onDetachedFromWindow();
    }

    private boolean current(int request) { return request == ticket && isAttachedToWindow(); }

    private void guest(String title, String hint) {
        name.setText(title);
        accountHint.setText(hint);
        accountLabel.setText("星汇账号");
        favoriteHint.setText(a.privateMode ? "隐私空间不展示在线收藏" : "登录后查看收藏的影片");
        historyHint.setText(a.privateMode ? "隐私空间不展示在线历史" : "登录后继续上次的播放");
    }

    private void loadCount(boolean history, int request, String owner) {
        try {
            if (!current(request) || !owner.equals(session.verifiedMemberId())) return;
            int count = TvCmsLibrarySummary.count(session, history);
            a.ui.post(() -> {
                if (!current(request) || !owner.equals(session.verifiedMemberId())) return;
                (history ? historyHint : favoriteHint).setText(history
                        ? (count == 0 ? "暂无记录，去片库发现好片" : count + " 条观看记录 · 继续上次的播放")
                        : (count == 0 ? "暂无收藏，在影片详情页添加" : count + " 部已收藏影片 · 查看我的片单"));
            });
        } catch (IOException failure) {
            a.ui.post(() -> {
                if (!current(request)) return;
                if (!owner.equals(session.verifiedMemberId())) {
                    guest("请重新登录", "登录后，即可同步收藏和观看记录。");
                } else {
                    (history ? historyHint : favoriteHint).setText("暂时无法加载 · 点击进入列表重试");
                }
            });
        }
    }

    private TextView libraryCard(LinearLayout parent, String title, String hint, int icon,
            int fill, int accent, Runnable open, boolean margin) {
        LinearLayout card = row();
        card.setPadding(dp(17), dp(12), dp(24), dp(12));
        LinearLayout info = column();
        TextView label = text(title, 19, TEXT);
        label.setTypeface(null, Typeface.BOLD);
        info.addView(label);
        gap(info, 8);
        TextView subtitle = text(hint, 12, MUTED);
        info.addView(subtitle);
        card.addView(info, new LayoutParams(0, -2, 1));
        card.addView(new Glyph(icon, accent), new LayoutParams(dp(52), dp(52)));
        focus(card, fill, 12, open);
        LayoutParams size = new LayoutParams(0, dp(84), 1);
        if (margin) size.rightMargin = dp(12);
        parent.addView(card, size);
        return subtitle;
    }

    private void service(LinearLayout parent, String title, String detail, Runnable open, boolean margin) {
        LinearLayout card = column();
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout heading = row();
        TextView label = text(title, 14, TEXT);
        label.setTypeface(null, Typeface.BOLD);
        heading.addView(label, new LayoutParams(0, -2, 1));
        heading.addView(text("›", 17, MUTED));
        card.addView(heading);
        gap(card, 7);
        card.addView(text(detail, 11, MUTED));
        focus(card, SURFACE, 9, open);
        LayoutParams size = new LayoutParams(0, dp(68), 1);
        if (margin) size.rightMargin = dp(10);
        parent.addView(card, size);
    }

    private void focus(View view, int fill, int radius, Runnable open) {
        view.setId(View.generateViewId());
        view.setFocusable(true);
        view.setFocusableInTouchMode(true);
        view.setClickable(true);
        UiCompat.setDefaultFocusHighlightEnabled(view, false);
        view.setBackground(surface(fill, false, radius));
        view.setOnFocusChangeListener((v, focused) -> v.setBackground(surface(fill, focused, radius)));
        a.pressFeedback(view);
        view.setOnClickListener(v -> open.run());
    }

    private android.graphics.drawable.GradientDrawable surface(int fill, boolean focused, int radius) {
        return TvV17Surface.rounded(fill, dp(radius),
                focused ? 0xffdfcba9 : (fill == 0 ? 0 : 0xff414143), dp(focused ? 2 : 0.5f));
    }

    private void sectionTitle(String title, int space) {
        gap(this, space);
        TextView heading = text(title, 19, TEXT);
        heading.setTypeface(null, Typeface.BOLD);
        addView(heading);
        gap(this, 12);
    }
    private void openFavorites() { a.open(new MainActivity.Screen(() -> new FavoritesScreen(a).show()), true); }
    private void openHistory() { a.open(new MainActivity.Screen(a::historyPage), true); }
    private int dp(float value) { return a.dp(value); }
    private void gap(LinearLayout target, int size) { target.addView(new View(a), new LayoutParams(1, dp(size))); }
    private LinearLayout row() { LinearLayout row = new LinearLayout(a); row.setGravity(Gravity.CENTER_VERTICAL); return row; }
    private LinearLayout column() { LinearLayout col = new LinearLayout(a); col.setOrientation(VERTICAL); return col; }
    private TextView text(String value, float size, int color) {
        TextView view = a.text(value, size, color);
        view.setSingleLine(true);
        view.setEllipsize(TextUtils.TruncateAt.END);
        return view;
    }

    /** Native outline icons, independent of device fonts. */
    private final class Glyph extends View {
        private final int kind;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        Glyph(int kind, int color) {
            super(a);
            this.kind = kind;
            paint.setColor(color);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
            setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        }
        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float unit = Math.min(getWidth(), getHeight()) / 64f;
            canvas.save();
            canvas.translate((getWidth() - unit * 64) / 2, (getHeight() - unit * 64) / 2);
            canvas.scale(unit, unit);
            paint.setStrokeWidth(kind == 0 ? 1.5f : 2.5f);
            if (kind == 0) {
                canvas.drawCircle(32, 24, 9, paint);
                canvas.drawArc(new RectF(14, 38, 50, 64), 185, 170, false, paint);
            } else if (kind == 1) {
                path.reset();
                path.moveTo(16, 10); path.lineTo(48, 10); path.lineTo(48, 53);
                path.lineTo(32, 43); path.lineTo(16, 53); path.close();
                canvas.drawPath(path, paint);
            } else {
                canvas.drawCircle(32, 32, 20, paint);
                canvas.drawLine(32, 32, 32, 19, paint);
                canvas.drawLine(32, 32, 42, 38, paint);
            }
            canvas.restore();
        }
    }
}
