package com.pilipala.wjcms;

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
public final class CmsLibraryPanel extends LinearLayout {
    public interface Playback {
        boolean supports(CmsLibrary.Row row);
        void open(CmsLibrary.Row row);
    }

    private interface Mutation { void run() throws IOException; }

    private final CmsAccountSession session;
    private final boolean history;
    private final Playback playback;
    private final Runnable signIn;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final int color;
    private int ticket;
    private int offset;
    private boolean current;

    public CmsLibraryPanel(Context context, CmsAccountSession session, boolean history,
            Playback playback, Runnable signIn, int color) {
        super(context);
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
                    show(selected, new Runnable() {
                        @Override public void run() { render(page, from); }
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
        if (page.rows.isEmpty()) {
            if (from > 0) load(Math.max(0, from - 20));
            else text(history ? "暂无观看记录" : "暂无收藏");
            return;
        }
        if (history) {
            button("清空", new Runnable() {
                @Override public void run() {
                    confirm("清空观看记录？", new Mutation() {
                        @Override public void run() throws IOException { session.library().clearHistory(); }
                    }, 0);
                }
            });
        }
        for (final CmsLibrary.Row row : page.rows) {
            final String name = row.name.isEmpty() ? "影片" : row.name;
            if (playback.supports(row)) button(name, new Runnable() {
                @Override public void run() { playback.open(row); }
            });
            else text(name);
            if (history && !row.episode.isEmpty()) {
                String progress = row.seekSeconds > 0 ? " · " + (row.seekSeconds / 60) + " 分 " + (row.seekSeconds % 60) + " 秒" : "";
                text(row.episode + progress);
            }
            if (history) {
                Button remove = button("⌫", new Runnable() {
                    @Override public void run() {
                        confirm("删除「" + name + "」的观看记录？", new Mutation() {
                            @Override public void run() throws IOException { session.library().deleteHistory(row.recordId); }
                        }, offset);
                    }
                });
                remove.setContentDescription("删除 " + name + " 的观看记录");
            } else if (row.item != null && playback.supports(row)) {
                Button favorite = button("♥", new Runnable() {
                    @Override public void run() {
                        mutate(new Mutation() {
                            @Override public void run() throws IOException {
                                if (session.library().setFavorite(row.item, row.name, false))
                                    throw new IOException("收藏状态尚未更新");
                            }
                        }, offset);
                    }
                });
                favorite.setContentDescription("取消收藏 " + name);
            }
        }
        if (from > 0) button("上一页", new Runnable() {
            @Override public void run() { load(Math.max(0, offset - 20)); }
        });
        if (page.more) button("下一页", new Runnable() {
            @Override public void run() { load(offset + 20); }
        });
    }

    private void confirm(String title, final Mutation mutation, final int reload) {
        new AlertDialog.Builder(getContext()).setTitle(title).setNegativeButton("取消", null)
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

    /** 读取和删除片库记录时使用本端提供的加载提示 */
    private int loading() {
        removeAllViews();
        TextView waiting = text("正在加载…");
        if (getContext() instanceof CmsLoadingHost) ((CmsLoadingHost) getContext()).showLoading(waiting);
        return ++ticket;
    }

    private void show(final int selected, final Runnable action) {
        ui.post(new Runnable() {
            @Override public void run() {
                if (current && selected == ticket) action.run();
            }
        });
    }

    /** 返回已经挂载的状态行，供等待阶段附加图标 */
    private TextView text(String value) {
        TextView label = new TextView(getContext());
        label.setText(value);
        label.setTextColor(color);
        label.setTextSize(17);
        label.setPadding(0, dp(8), 0, dp(8));
        addView(label);
        return label;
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
