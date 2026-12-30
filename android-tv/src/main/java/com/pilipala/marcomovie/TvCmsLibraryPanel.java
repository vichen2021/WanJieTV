package com.pilipala.marcomovie;

import com.pilipala.wjcms.*;
import android.graphics.Color;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.text.TextUtils;

import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.IOException;

/** Account library with pagination and direct actions to remove server records. */
final class TvCmsLibraryPanel extends LinearLayout {


    private interface Mutation { void run() throws IOException; }

    private final CmsAccountSession session;
    private final boolean history;
    private final CmsLibraryPanel.Playback playback;
    private final MainActivity a;
    private int totalCount;
    private final Runnable signIn;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final int color;
    private int ticket;
    private int offset;
    private boolean current;

    TvCmsLibraryPanel(MainActivity context, CmsAccountSession session, boolean history,
            CmsLibraryPanel.Playback playback, Runnable signIn, int color) {
        super(context);
        this.a = context;
        this.session = session;
        this.history = history;
        this.playback = playback;
        this.signIn = signIn;
        this.color = color;
        setOrientation(VERTICAL);
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        current = true;
        load(0);
    }

    @Override protected void onDetachedFromWindow() {
        current = false;
        ticket++;
        super.onDetachedFromWindow();
    }

    private void load(final int from) {
        final int selected = loading();
        CmsAccountSession.enqueue(new Runnable() {
            @Override public void run() {
                try {
                    final CmsLibrary.Page page = session.library().list(history, from);
                    final int count = TvCmsLibrarySummary.count(session, history);

                    show(selected, new Runnable() {
                        @Override public void run() { totalCount = count; render(page, from); }
                    });
                } catch (final IOException failure) {
                    failure(selected, failure);
                }
            }
        });
    }

    private void render(CmsLibrary.Page page, int from) {
        removeAllViews();
        offset = from;
        LinearLayout header = new LinearLayout(a);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = label((history ? "最近观看" : "全部收藏") + " · " + totalCount, 20, color);
        title.setTypeface(null, Typeface.BOLD);
        header.addView(title, new LayoutParams(0, dp(52), 1));
        TextView action = action(history ? "清空" : "刷新", false, () -> {
            if (history) confirm("清空观看记录？", () -> session.library().clearHistory(), 0);
            else load(0);
        });
        action.setEnabled(!history || !page.rows.isEmpty());
        header.addView(action, new LayoutParams(dp(72), dp(42)));
        addView(header);
        if (page.rows.isEmpty()) {
            if (from > 0) load(Math.max(0, from - 20));
            else text(history ? "暂无观看记录，播放影片后会显示在这里" : "暂无收藏，在影片详情页点击收藏即可添加");
            return;
        }
        final int binding = ticket;
        View firstPlay = null, previousPlay = null, previousDelete = action;
        for (final CmsLibrary.Row row : page.rows) {
            android.util.Pair<TextView, TextView> buttons = addRow(row, binding);
            if (!history) continue;
            View play = buttons.first;
            View delete = buttons.second;
            previousDelete.setNextFocusDownId(delete.getId());
            delete.setNextFocusUpId(previousDelete.getId());
            previousDelete = delete;
            if (!play.isEnabled()) continue;
            play.setNextFocusRightId(delete.getId());
            delete.setNextFocusLeftId(play.getId());
            if (previousPlay == null) {
                firstPlay = play;
                play.setTag("cms-history-play");
                if (a.homeDock != null) play.setNextFocusUpId(a.homeDock.activeItem().getId());
            } else {
                previousPlay.setNextFocusDownId(play.getId());
                play.setNextFocusUpId(previousPlay.getId());
            }
            previousPlay = play;
        }
        LinearLayout paging = new LinearLayout(a);
        paging.setGravity(Gravity.RIGHT);
        if (from > 0) paging.addView(action("上一页", true, () -> load(Math.max(0, offset - 20))));
        if (page.more) paging.addView(action("下一页", true, () -> load(offset + 20)));
        addView(paging);
        if (firstPlay != null) {
            action.setNextFocusLeftId(firstPlay.getId());
            previousPlay.setNextFocusDownId(paging.getChildCount() == 0
                    ? previousPlay.getId() : paging.getChildAt(0).getId());
            for (int i = 0; i < paging.getChildCount(); i++) {
                paging.getChildAt(i).setNextFocusUpId(previousPlay.getId());
            }
            firstPlay.requestFocus();
        } else if (!history) action.requestFocus();
    }

    /** 展示收藏或历史记录，并从对应站点补全影片详情 */
    private android.util.Pair<TextView, TextView> addRow(final CmsLibrary.Row row, final int binding) {
        final String name = row.name.isEmpty() ? "影片" : row.name;
        LinearLayout line = new LinearLayout(a);
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.setPadding(0, dp(14), 0, dp(14));
        FrameLayout poster = new FrameLayout(a);
        poster.setBackground(shape(0xff283c4c, 0));
        poster.setClipToOutline(true);
        TextView placeholder = label(name, 13, color);
        placeholder.setGravity(Gravity.CENTER);
        placeholder.setPadding(dp(5), 0, dp(5), 0);
        poster.addView(placeholder, new FrameLayout.LayoutParams(-1, -1));
        ImageView art = new ImageView(a);
        art.setScaleType(ImageView.ScaleType.CENTER_CROP);
        poster.addView(art, new FrameLayout.LayoutParams(-1, -1));
        line.addView(poster, new LayoutParams(dp(68), dp(96)));
        LinearLayout info = new LinearLayout(a);
        info.setOrientation(VERTICAL);
        info.setGravity(Gravity.CENTER_VERTICAL);
        LayoutParams infoLp = new LayoutParams(0, dp(96), 1);
        infoLp.setMargins(dp(14), 0, dp(16), 0);
        line.addView(info, infoLp);
        TextView title = label(name, 18, color);
        title.setTypeface(null, Typeface.BOLD);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(title);
        String progress = time(row.seekSeconds) + " / " + (row.totalSeconds > 0 ? time(row.totalSeconds) : "--:--");
        TextView subtitle = label(history ? join(TvV17DetailScreen.formatEpisodeLabel(row.episode), progress) : row.subtitle, 14, 0xffb8c3d1);
        subtitle.setSingleLine(true);
        subtitle.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(subtitle);
        Cms.Site site = CmsLibraryScreen.find(a, row);
        TextView source = label(site != null ? site.name : "播放服务暂不可用", 14, 0xffb8c3d1);
        source.setSingleLine(true);
        source.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(source);
        if (history) {
            android.widget.ProgressBar bar = new android.widget.ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal);
            bar.setMax(1000);
            bar.setProgress(row.totalSeconds > 0 ? (int) Math.min(1000, row.seekSeconds * 1000L / row.totalSeconds) : 0);
            bar.setProgressTintList(android.content.res.ColorStateList.valueOf(0xff8cc9ff));
            bar.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(0xff303e50));
            LayoutParams lp = new LayoutParams(-1, dp(3));
            lp.topMargin = dp(8);
            info.addView(bar, lp);
        }
        TextView open = action(history ? "播放" : "查看详情", true, () -> playback.open(row));
        open.setContentDescription((history ? "继续播放 " : "查看详情 ") + name);
        open.setEnabled(playback.supports(row));
        open.setAlpha(open.isEnabled() ? 1f : .45f);
        open.setSingleLine(true);
        int actionWidth = Math.max(dp(history ? 64 : 112),
                (int) Math.ceil(open.getPaint().measureText(open.getText().toString()))
                        + open.getPaddingLeft() + open.getPaddingRight() + dp(12));
        line.addView(open, new LayoutParams(actionWidth, dp(44)));
        TextView remove = action("", false, () -> {
            if (history) confirm("删除「" + name + "」的观看记录？", () -> session.library().deleteHistory(row.recordId), offset);
            else mutate(() -> {
                if (session.library().setFavorite(row.item, row.name, false)) throw new IOException("收藏状态尚未更新");
            }, offset);
        });
        remove.setTextSize(25);
        remove.setCompoundDrawablesWithIntrinsicBounds(new RowActionIcon(a, history), null, null, null);
        remove.setContentDescription((history ? "删除观看记录 " : "取消收藏 ") + name);
        remove.setEnabled(history || (row.item != null && playback.supports(row)));
        LayoutParams removeLp = new LayoutParams(dp(48), dp(42));
        removeLp.leftMargin = dp(10);
        line.addView(remove, removeLp);
        addView(line, new LayoutParams(-1, -2));
        View divider = new View(a);
        divider.setBackgroundColor(0xff27313f);
        addView(divider, new LayoutParams(-1, dp(1)));
        if (site != null) {
            a.details.execute(() -> {
                try {
                    Cms.Listing result = Cms.listing(site, a.engine(site).detail(row.item.id));
                    if (result.videos.isEmpty()) return;
                    Cms.Video video = result.videos.get(0);
                    ui.post(() -> {
                        if (!current || ticket != binding) return;
                        if (video.poster != null && !video.poster.isEmpty()) a.poster(video.poster, art);
                        if (!history) subtitle.setText(join(video.year, video.genre, video.remarks));
                        for (int i = 0; i < video.lines.size(); i++) {
                            if ((!history && i == 0) || row.line.equals(video.lines.get(i).name)) {
                                source.setText("线路 " + (i + 1));
                                break;
                            }
                        }
                    });
                } catch (Exception ignored) { /* Keep truthful record metadata and title placeholder. */ }
            });
        }
        return new android.util.Pair<>(open, remove);
    }

    private static String join(String... values) {
        StringBuilder text = new StringBuilder();
        for (String value : values) if (value != null && !value.trim().isEmpty()) {
            if (text.length() > 0) text.append(" · ");
            text.append(value.trim());
        }
        return text.toString();
    }

    private static String time(int seconds) {
        return seconds >= 3600
                ? String.format(java.util.Locale.ROOT, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
                : String.format(java.util.Locale.ROOT, "%02d:%02d", seconds / 60, seconds % 60);
    }

    private TextView label(String text, int size, int tint) {
        TextView label = new TextView(a);
        label.setText(text);
        label.setTextSize(size);
        label.setTextColor(tint);
        label.setGravity(Gravity.CENTER_VERTICAL);
        label.setPadding(0, dp(2), 0, dp(2));
        return label;
    }

    private GradientDrawable shape(int fill, int stroke) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(fill);
        bg.setCornerRadius(dp(6));
        if (stroke != 0) bg.setStroke(dp(2), stroke);
        return bg;
    }

    private TextView action(String title, boolean filled, Runnable click) {
        TextView view = label(title, 16, filled ? color : 0xff8cc9ff);
        view.setGravity(Gravity.CENTER);
        view.setPadding(dp(12), dp(6), dp(12), dp(6));
        view.setMinHeight(dp(42));
        view.setId(View.generateViewId());
        view.setFocusable(true);
        view.setClickable(true);
        view.setBackground(shape(filled ? 0xff202e40 : Color.TRANSPARENT, 0));
        view.setOnFocusChangeListener((v, focused) -> {
            view.setBackground(shape(focused ? 0xff294966 : filled ? 0xff202e40 : Color.TRANSPARENT, focused ? 0xff8cc9ff : 0));
        });
        view.setOnClickListener(v -> click.run());
        return view;
    }

    private static final class RowActionIcon extends android.graphics.drawable.Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int size;
        private final boolean trash;
        RowActionIcon(MainActivity a, boolean trash) { size = a.dp(22); this.trash = trash; }
        @Override public int getIntrinsicWidth() { return size; }
        @Override public int getIntrinsicHeight() { return size; }
        @Override public void draw(Canvas canvas) {
            canvas.save();
            canvas.translate(getBounds().left, getBounds().top);
            canvas.scale(getBounds().width() / 24f, getBounds().height() / 24f);
            paint.setColor(0xff8cc9ff); paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(1.8f);
            if (!trash) {
                paint.setStyle(Paint.Style.FILL);
                Path heart = new Path();
                heart.moveTo(12, 21);
                heart.cubicTo(9, 18, 2, 13, 2, 7);
                heart.cubicTo(2, 1, 9, 1, 12, 6);
                heart.cubicTo(15, 1, 22, 1, 22, 7);
                heart.cubicTo(22, 13, 15, 18, 12, 21);
                heart.close();
                canvas.drawPath(heart, paint);
                canvas.restore();
                return;
            }
            canvas.drawLine(4, 6, 20, 6, paint);
            canvas.drawLine(9, 3, 15, 3, paint);
            Path path = new Path(); path.moveTo(6, 6); path.lineTo(7, 21); path.lineTo(17, 21); path.lineTo(18, 6);
            canvas.drawPath(path, paint);
            canvas.drawLine(10, 9, 10, 18, paint); canvas.drawLine(14, 9, 14, 18, paint);
            canvas.restore();
        }
        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
        @Override public void setColorFilter(android.graphics.ColorFilter filter) { paint.setColorFilter(filter); }
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
    }

    private void confirm(String title, final Mutation mutation, final int reload) {
        new AppDialog.Builder(a).setTitle(title).setDefaultFocusButton(DialogInterface.BUTTON_NEGATIVE).setNegativeButton("取消", null)
                .setPositiveButton("确认", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) { mutate(mutation, reload); }
                }).show();
    }

    private void mutate(final Mutation mutation, final int reload) {
        final int selected = loading();
        CmsAccountSession.enqueue(new Runnable() {
            @Override public void run() {
                try {
                    mutation.run();
                    show(selected, new Runnable() {
                        @Override public void run() { load(reload); }
                    });
                } catch (final IOException failure) {
                    failure(selected, failure);
                }
            }
        });
    }

    private void failure(int selected, final IOException error) {
        show(selected, new Runnable() {
            @Override public void run() {
                removeAllViews();
                if (error instanceof CmsAccountClient.Failure && ((CmsAccountClient.Failure) error).expired) {
                    text("请登录后查看");
                    button("登录", signIn);
                } else {
                    text("暂时无法连接，请重试");
                    button("重新加载", new Runnable() {
                        @Override public void run() { load(offset); }
                    });
                }
            }
        });
    }

    /** 列表请求和批量操作共用居中加载态，保留原有请求代次 */
    private int loading() {
        removeAllViews();
        FrameLayout container = new FrameLayout(a);
        int size = dp(BrandLogoLoaderView.SIZE_DP);
        container.addView(new BrandLogoLoaderView(a), new FrameLayout.LayoutParams(size, size, Gravity.CENTER));
        int inset = a.homeDock == null ? 0 : a.homeDock.pageTopInset();
        int height = a.windowHeight() - inset - a.body.getPaddingTop() - a.body.getPaddingBottom();
        addView(container, new LayoutParams(LayoutParams.MATCH_PARENT, Math.max(size, height)));
        return ++ticket;
    }

    private void show(final int selected, final Runnable action) {
        ui.post(new Runnable() {
            @Override public void run() {
                if (current && selected == ticket) action.run();
            }
        });
    }

    private void text(String value) {
        TextView label = new TextView(getContext());
        label.setText(value);
        label.setTextColor(color);
        label.setTextSize(17);
        label.setPadding(0, dp(8), 0, dp(8));
        addView(label);
    }

    private Button button(String title, final Runnable onClick) {
        Button button = new Button(getContext());
        button.setAllCaps(false);
        button.setText(title);
        button.setTextSize(17);
        button.setMinHeight(dp(48));
        button.setOnClickListener(new OnClickListener() {
            @Override public void onClick(View view) { onClick.run(); }
        });
        addView(button, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        return button;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
