package com.pilipala.marcomovie;

import android.graphics.Rect;
import android.os.SystemClock;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import android.widget.TextView;


/** Opt-in, main-thread timings for a normal TV detail visit. Outputs only timings and counts. */
final class TvEpisodeFirstPaint
        implements ViewTreeObserver.OnDrawListener,
                ViewTreeObserver.OnGlobalFocusChangeListener,
                View.OnAttachStateChangeListener {
    private static final String TAG = "MarcoDetailPerf";
    private static int nextVisit;
    private static TvEpisodeFirstPaint active;
    private static long clickTime;
    private final int visit = ++nextVisit;
    private final View root;
    private final ViewGroup grid, sources;
    private final long started;
    private final Rect visible = new Rect();
    private final Slot[] slots = new Slot[4];
    private ViewGroup row;
    private int goal, textPeak, summaryPeak;
    private long gridVisible;
    private boolean drawn, sourceReady, linesReady;

    /** Scope the timestamp to synchronous navigation from this main-thread click. */
    static void fromClick(Runnable action) {
        if (clickTime != 0 || !Log.isLoggable(TAG, Log.DEBUG)) {
            action.run();
            return;
        }
        clickTime = SystemClock.uptimeMillis();
        try {
            action.run();
        } finally {
            clickTime = 0;
        }
    }

    static long start() {
        if (clickTime != 0) {
            long started = clickTime;
            clickTime = 0;
            return started;
        }
        return Log.isLoggable(TAG, Log.DEBUG) ? SystemClock.uptimeMillis() : 0;
    }

    static void attach(View root, long started, boolean playable) {
        if (started == 0) return;
        if (active != null) active.close();
        active = new TvEpisodeFirstPaint(root, started);
        active.log("open", "lines_ready=" + (playable ? 1 : 0));
    }

    private TvEpisodeFirstPaint(View root, long started) {
        this.root = root;
        this.started = started;
        grid = root.findViewWithTag("detail-tier3-grid");
        sources = root.findViewWithTag("detail-tier1-rail");
        root.addOnAttachStateChangeListener(this);
        root.getViewTreeObserver().addOnDrawListener(this);
        root.getViewTreeObserver().addOnGlobalFocusChangeListener(this);
    }

    private boolean owns(View card) {
        for (ViewParent p = card.getParent(); p != null; p = p.getParent())
            if (p == root) return true;
        return false;
    }

    private static final class Slot {
        final View card;
        final TextView number, summary;

        Slot(View card) {
            this.card = card;
            number = card instanceof TextView ? (TextView) card : card.findViewWithTag("episode-card-number");
            summary = card.findViewWithTag("episode-preview-summary");
        }
    }

    private boolean fullyVisible(View v) {
        return v.getWidth() > 0
                && v.getHeight() > 0
                && v.isShown()
                && v.getLocalVisibleRect(visible)
                && visible.width() >= v.getWidth() - 1
                && visible.height() >= v.getHeight() - 1;
    }

    /** 记录纯文字选集卡片的首屏可见数量 */
    @Override
    public void onDraw() {
        if (!drawn) {
            drawn = true;
            log("detail_draw", "");
        }
        // The first source-rail child always switches warehouses. Actual site buttons follow it.
        if (!sourceReady && sources != null && sources.getChildCount() > 1) {
            sourceReady = true;
            log("ready_source", "");
        }
        if (grid == null || grid.getChildCount() == 0) return;
        ViewGroup first = (ViewGroup) grid.getChildAt(0);
        if (!linesReady && (first.getChildAt(0) instanceof TvEpisodeFocusCard
                || first.getChildAt(0) instanceof android.widget.Button)) {
            linesReady = true;
            log("lines_ready", "");
        }
        if (!grid.isShown() || !root.hasWindowFocus()) return;
        if (!first.getLocalVisibleRect(visible) || visible.isEmpty()) return;
        if (gridVisible == 0) {
            gridVisible = SystemClock.uptimeMillis();
            log("grid_visible", "");
        }
        if (row != first) {
            row = first;
            goal = 0;
            for (int i = 0; i < Math.min(first.getChildCount(), slots.length); i++) {
                View card = first.getChildAt(i);
                if (card instanceof TvEpisodeFocusCard || card instanceof android.widget.Button)
                    slots[goal++] = new Slot(card);
            }
            for (int i = goal; i < slots.length; i++) slots[i] = null;
        }
        int texts = 0, summaries = 0;
        for (int i = 0; i < goal; i++) {
            Slot s = slots[i];
            if (s.number.length() == 0 || !fullyVisible(s.number)) continue;
            // 紧凑按钮没有小结节点，首屏统计只要求集数文字完整可见。
            if (s.summary != null && (s.summary.length() == 0 || !fullyVisible(s.summary))) continue;
            texts++;
            if (s.card instanceof TvEpisodeFocusCard
                    && ((TvEpisodeFocusCard) s.card).hasEpisodeOverview()) summaries++;
        }
        if (texts > textPeak || summaries > summaryPeak) {
            textPeak = Math.max(textPeak, texts);
            summaryPeak = Math.max(summaryPeak, summaries);
            log(
                    "row_draw",
                    "row="
                            + goal
                            + " texts="
                            + texts
                            + " summaries="
                            + summaries);
        }
    }

    /** 记录选集焦点切换，不再观测图片 */
    @Override
    public void onGlobalFocusChanged(View old, View target) {
        if (!(old instanceof TvEpisodeFocusCard)
                || !(target instanceof TvEpisodeFocusCard)
                || !owns(old)
                || !owns(target)) return;
        log("focus", "");
    }

    private void log(String event, String counts) {
        long now = SystemClock.uptimeMillis();
        Log.i(
                TAG,
                "visit="
                        + visit
                        + " event="
                        + event
                        + " page_ms="
                        + (now - started)
                        + " grid_ms="
                        + (gridVisible == 0 ? -1 : now - gridVisible)
                        + " "
                        + counts);
    }

    @Override
    public void onViewAttachedToWindow(View v) {}

    @Override
    public void onViewDetachedFromWindow(View v) {
        close();
    }

    /** 结束文字首屏统计并解除观察器 */
    private void close() {
        if (active != this) return;
        active = null;
        root.removeOnAttachStateChangeListener(this);
        ViewTreeObserver obs = root.getViewTreeObserver();
        if (obs.isAlive()) {
            obs.removeOnDrawListener(this);
            obs.removeOnGlobalFocusChangeListener(this);
        }
        log(
                "close",
                "peak_texts="
                        + textPeak
                        + " peak_summaries="
                        + summaryPeak);
    }
}
