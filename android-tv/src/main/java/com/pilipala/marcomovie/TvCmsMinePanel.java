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
    private static final int TEXT = TvV17Theme.TEXT;
    private static final int MUTED = TvV17Theme.MUTED;
    private final MainActivity a;
    private final CmsAccountSession session;
    private final TextView name, accountLabel, favoriteHint, historyHint;
    private int ticket;

    TvCmsMinePanel(MainActivity activity) {
        super(activity);
        a = activity;
        session = CmsAccountScreen.session(a);
        setOrientation(VERTICAL);
        setClipChildren(false);
        if (a.homeDock == null) {
            TextView heading = text("我的", 28, TEXT);
            heading.setTypeface(null, Typeface.BOLD);
            a.addTvBackHeading(this, heading, a::onBackPressed);
            gap(this, 14);
        }

        LinearLayout profile = row();
        profile.setPadding(dp(20), dp(16), dp(22), dp(16));
        profile.setBackground(TvPageSurface.panel(a, 12));
        Glyph avatar = new Glyph(0, 0xff75caff);
        avatar.setBackground(TvV17Surface.rounded(0x335aaeff, dp(30), 0, 0));
        profile.addView(avatar, new LayoutParams(dp(56), dp(56)));
        LinearLayout identity = column();
        accountLabel = text("星汇账号", 12, MUTED);
        name = text("", 24, TEXT);
        name.setTypeface(null, Typeface.BOLD);
        identity.addView(accountLabel);
        gap(identity, 5);
        identity.addView(name);
        LayoutParams identitySize = new LayoutParams(0, -2, 1);
        identitySize.leftMargin = dp(17);
        identitySize.rightMargin = dp(18);
        profile.addView(identity, identitySize);
        TextView account = text("进入账号资料  ›", 15, TEXT);
        account.setTypeface(null, Typeface.BOLD);
        account.setGravity(Gravity.CENTER);
        focus(account, 26, account, null, null, 0, () -> CmsAccountScreen.open(a));
        profile.addView(account, new LayoutParams(dp(146), dp(46)));
        addView(profile, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        sectionTitle("我的片单", 17);
        LinearLayout library = row();
        favoriteHint = libraryCard(library, "我的收藏", 1, 0xffffb454, this::openFavorites, true);
        historyHint = libraryCard(library, "观看历史", 2, 0xff65caff, this::openHistory, false);
        addView(library);

        sectionTitle("服务与设置", 17);
        LinearLayout services = row();
        service(services, "账号数据", () -> CmsAccountScreen.open(a), true);
        service(services, "网盘与账号", () -> AccountPanel.show(a, null), true);
        service(services, "内容服务",
                () -> a.open(new MainActivity.Screen(() -> CmsAccountScreen.showPublic(a, true)), true), true);
        service(services, "应用公告", () -> new NoticeScreen(a).open(), true);
        service(services, "系统设置", () -> a.open(new MainActivity.Screen(a::settings), true), true);
        service(services, "意见反馈", () -> CmsAccountScreen.openFeedback(a), false);
        addView(services);

        // Keep existing device utilities accessible below the prototype's primary sections.
        sectionTitle("设备与隐私", 17);
        LinearLayout tools = row();
        service(tools, "移动硬盘", () -> a.open(new MainActivity.Screen(() -> new TvLocalDriveScreen(a).show()), true), true);
        service(tools, "无线投屏", () -> a.open(new MainActivity.Screen(a::castScreen), true), true);
        service(tools, "蜘蛛网关", () -> SpiderGatewayDialog.show(a), true);
        service(tools, a.privateMode ? "退出隐私" : "隐私空间", () -> PrivacySpace.openTv(a), false);
        addView(tools);
    }

    /** 账号恢复与两张片单卡分别等待，离页后由原请求代次丢弃迟到结果 */
    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        final int request = ++ticket;
        if (a.privateMode) { guest("隐私空间"); return; }
        if (session == null) { guest("账号暂不可用"); return; }
        name.setText("");
        accountLabel.setText("星汇账号");
        showAccount(session.displayProfile());
        BrandLogoLoaderView.setInline(name, name.getText().length() == 0);
        favoriteHint.setText("");
        historyHint.setText("");
        CmsAccountSession.enqueue(() -> {
            try {
                session.hasSession();
                a.ui.post(() -> { if (current(request)) showAccount(session.displayProfile()); });
                CmsAccountClient.Profile profile = session.restoreOrRegister();
                boolean signed = session.hasSession();
                a.ui.post(() -> {
                    if (!current(request)) return;
                    BrandLogoLoaderView.setInline(name, false);
                    if (profile == null) {
                        if (signed) unavailable();
                        else guest("登录星汇账号");
                    } else if (profile.id.equals(session.verifiedMemberId())) {
                        showAccount(profile);
                        // 资料确认后才会请求片单，避免账号恢复期间同时显示三个动画。
                        BrandLogoLoaderView.setInline(favoriteHint, true);
                        BrandLogoLoaderView.setInline(historyHint, true);
                    } else {
                        guest("请重新登录");
                    }
                });
                if (profile != null) {
                    loadCount(false, request, profile.id);
                    loadCount(true, request, profile.id);
                }
            } catch (IOException failure) {
                a.ui.post(() -> { if (current(request)) unavailable(); });
            }
        });
    }

    /** 账号已有缓存资料时立即展示，后台校验不占据账号标题 */
    private void showAccount(CmsAccountClient.Profile profile) {
        if (profile == null || a.privateMode) return;
        BrandLogoLoaderView.setInline(name, false);
        name.setText(profile.nickName.isEmpty() ? profile.memberName : profile.nickName);
        accountLabel.setText("星汇账号" + (profile.groupName.isEmpty() ? "" : " · " + profile.groupName));
    }

    /** 资料请求失败后保留缓存信息，结束片单等待 */
    private void unavailable() {
        clearLoading();
        CmsAccountClient.Profile cached = session.displayProfile();
        if (cached != null) showAccount(cached);
        else if (!session.hasSession()) { guest("请重新登录"); return; }
        else name.setText("账号暂不可用");
        favoriteHint.setText("暂时无法加载");
        historyHint.setText("暂时无法加载");
    }

    @Override protected void onDetachedFromWindow() {
        ticket++;
        super.onDetachedFromWindow();
    }

    private boolean current(int request) { return request == ticket && isAttachedToWindow(); }

    /** 未登录或账号失效时恢复静态状态 */
    private void guest(String title) {
        clearLoading();
        name.setText(title);
        accountLabel.setText("星汇账号");
        favoriteHint.setText(a.privateMode ? "隐私空间不展示在线收藏" : "登录后查看收藏的影片");
        historyHint.setText(a.privateMode ? "隐私空间不展示在线历史" : "登录后继续上次的播放");
    }

    /** 账号不可用时，后续两个计数请求不会提交 */
    private void clearLoading() {
        BrandLogoLoaderView.setInline(name, false);
        BrandLogoLoaderView.setInline(favoriteHint, false);
        BrandLogoLoaderView.setInline(historyHint, false);
    }

    /** 两张卡片各自在计数返回时结束等待 */
    private void loadCount(boolean history, int request, String owner) {
        TextView hint = history ? historyHint : favoriteHint;
        try {
            if (!current(request) || !owner.equals(session.verifiedMemberId())) return;
            int count = TvCmsLibrarySummary.count(session, history);
            a.ui.post(() -> {
                if (!current(request) || !owner.equals(session.verifiedMemberId())) return;
                BrandLogoLoaderView.setInline(hint, false);
                hint.setText(history
                        ? (count == 0 ? "暂无记录，去片库发现好片" : count + " 条观看记录 · 继续上次的播放")
                        : (count == 0 ? "暂无收藏，在影片详情页添加" : count + " 部已收藏影片 · 查看我的片单"));
            });
        } catch (IOException failure) {
            a.ui.post(() -> {
                if (!current(request)) return;
                if (!owner.equals(session.verifiedMemberId())) {
                    guest("请重新登录");
                } else {
                    BrandLogoLoaderView.setInline(hint, false);
                    hint.setText("暂时无法加载 · 点击进入列表重试");
                }
            });
        }
    }

    private TextView libraryCard(LinearLayout parent, String title, int icon,
            int accent, Runnable open, boolean margin) {
        LinearLayout card = row();
        card.setPadding(dp(17), dp(12), dp(24), dp(12));
        LinearLayout info = column();
        TextView label = text(title, 19, TEXT);
        label.setTypeface(null, Typeface.BOLD);
        info.addView(label);
        gap(info, 8);
        TextView subtitle = text("", 12, MUTED);
        info.addView(subtitle);
        card.addView(info, new LayoutParams(0, -2, 1));
        Glyph glyph = new Glyph(icon, accent);
        card.addView(glyph, new LayoutParams(dp(52), dp(52)));
        focus(card, 12, label, subtitle, glyph, accent, open);
        LayoutParams size = new LayoutParams(0, dp(84), 1);
        if (margin) size.rightMargin = dp(12);
        parent.addView(card, size);
        return subtitle;
    }

    private void service(LinearLayout parent, String title, Runnable open, boolean margin) {
        LinearLayout card = row();
        card.setBaselineAligned(false);
        card.setMinimumHeight(dp(50));
        card.setPadding(dp(12), dp(10), dp(12), dp(10));
        TextView label = text(title, 14, TEXT);
        label.setTypeface(null, Typeface.BOLD);
        card.addView(label, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
        TextView arrow = text("›", 17, MUTED);
        card.addView(arrow);
        focus(card, 9, label, arrow, null, 0, open);
        LayoutParams size = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1);
        if (margin) size.rightMargin = dp(10);
        parent.addView(card, size);
    }

    private void focus(View view, int radius, TextView label, TextView hint, Glyph glyph, int accent, Runnable open) {
        view.setId(View.generateViewId());
        view.setFocusable(true);
        view.setFocusableInTouchMode(true);
        view.setClickable(true);
        UiCompat.setDefaultFocusHighlightEnabled(view, false);
        view.setBackground(TvPageSurface.panel(a, radius));
        view.setOnFocusChangeListener((v, focused) -> {
            v.setBackground(focused ? TvV17Surface.rounded(TvV17Theme.FOCUS, dp(radius), 0, 0)
                    : TvPageSurface.panel(a, radius));
            label.setTextColor(focused ? TvV17Theme.FOCUS_TEXT : TEXT);
            if (hint != null) hint.setTextColor(focused ? TvPageSurface.INK : MUTED);
            if (glyph != null) {
                glyph.paint.setColor(focused ? TvPageSurface.INK : accent);
                glyph.invalidate();
            }
        });
        a.pressFeedback(view);
        view.setOnClickListener(v -> open.run());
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
