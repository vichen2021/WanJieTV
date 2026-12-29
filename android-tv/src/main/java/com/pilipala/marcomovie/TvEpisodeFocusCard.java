package com.pilipala.marcomovie;

import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewTreeObserver;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.LinkedHashSet;
import java.util.WeakHashMap;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** 仅展示分集文字和观看状态，不加载图片或抽取视频画面 */
final class TvEpisodeFocusCard extends LinearLayout {
    static final float SUMMARY_SP = 12.5f;
    private static final ThreadPoolExecutor LOOKUPS = pool("tv-episode-metadata", 2, 12);
    private static final WeakHashMap<View, Viewport> VIEWPORTS = new WeakHashMap<>();

    private static ThreadPoolExecutor pool(String name, int workers, int pending) {
        ThreadPoolExecutor pool =
                new ThreadPoolExecutor(
                        workers,
                        workers,
                        25,
                        TimeUnit.SECONDS,
                        new ArrayBlockingQueue<>(pending),
                        r -> {
                            Thread t = new Thread(r, name);
                            t.setDaemon(true);
                            return t;
                        },
                        new ThreadPoolExecutor.AbortPolicy());
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    /**
     * A single viewport observer per window. Only the settled, visible tiles start metadata
     * work.
     */
    private static final class Viewport
            implements ViewTreeObserver.OnScrollChangedListener,
                    ViewTreeObserver.OnGlobalLayoutListener,
                    Runnable {
        final View root;
        final LinkedHashSet<TvEpisodeFocusCard> cards = new LinkedHashSet<>();
        boolean scheduled, firstLayout = true;

        Viewport(View root) {
            this.root = root;
            root.getViewTreeObserver().addOnScrollChangedListener(this);
            root.getViewTreeObserver().addOnGlobalLayoutListener(this);
        }

        void schedule() {
            // Coalesce frequent scroll and layout callbacks. Plain rendering never queues network
            // work.
            if (!scheduled) {
                scheduled = true;
                if (firstLayout) root.postOnAnimation(this);
                else root.postDelayed(this, 110);
            }
        }

        @Override
        public void onGlobalLayout() {
            schedule();
        }

        @Override
        public void onScrollChanged() {
            schedule();
        }

        @Override
        public void run() {
            scheduled = false;
            firstLayout = false;
            for (TvEpisodeFocusCard card : cards) card.updateVisibility();
        }

        void remove(TvEpisodeFocusCard card) {
            cards.remove(card);
            if (!cards.isEmpty()) return;
            root.removeCallbacks(this);
            ViewTreeObserver observer = root.getViewTreeObserver();
            if (observer.isAlive()) {
                observer.removeOnScrollChangedListener(this);
                observer.removeOnGlobalLayoutListener(this);
            }
            VIEWPORTS.remove(root);
        }
    }

    private final MainActivity host;
    private final Handler clock = new Handler(Looper.getMainLooper());
    private final TextView number, status, title, summary;
    private final Rect visibleBounds = new Rect();
    private final int[] screenPosition = new int[2];
    private final Cms.Site site;
    private final Cms.Video video;
    private Future<?> lookup;
    private Viewport viewport;
    private Cms.Episode episode;
    private TvSeriesScraper.ScrapedEpisode scraped;
    private String label = "", statusLabel = "";
    private TvEpisodeMetadata info;
    private int epoch, ticket;
    private boolean loadingMetadata, warmFirstRow, lookedUp;
    private long retryMetadataAt;
    private int metadataAttempts;
    private boolean retryMetadataPosted;
    private final Runnable retryMetadata =
            () -> {
                retryMetadataPosted = false;
                if (current(epoch)) {
                    lookedUp = false;
                    startLookup();
                }
            };
    private boolean waitingForLookupSlot;
    private final Runnable retryLookup =
            () -> {
                waitingForLookupSlot = false;
                startLookup();
            };
    /** 创建保留焦点、观看状态和小结的纯文字选集卡片 */
    TvEpisodeFocusCard(MainActivity host, Cms.Site site, Cms.Video video, Cms.Line line) {
        super(host);
        this.host = host;
        this.site = site;
        this.video = video;
        setOrientation(VERTICAL);
        setFocusable(true);
        setFocusableInTouchMode(host.isTvDevice());
        UiCompat.setDefaultFocusHighlightEnabled(this, false);
        setClickable(true);
        setDescendantFocusability(FOCUS_BLOCK_DESCENDANTS);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        setAccessibilityDelegate(
                new View.AccessibilityDelegate() {
                    @Override
                    public void onInitializeAccessibilityNodeInfo(
                            View source, android.view.accessibility.AccessibilityNodeInfo node) {
                        super.onInitializeAccessibilityNodeInfo(source, node);
                        node.setClassName(android.widget.Button.class.getName());
                    }
                });
        int pad = host.dp(4);
        setPadding(pad, pad, pad, host.dp(6));

        LinearLayout body = host.vertical();
        body.setPadding(host.dp(4), host.dp(3), host.dp(4), 0);
        addView(body, new LayoutParams(-1, -2));
        LinearLayout labels = new LinearLayout(host);
        labels.setGravity(Gravity.CENTER_VERTICAL);
        body.addView(labels, new LayoutParams(-1, -2));
        number = field("episode-card-number", 14, 0xfff4f7fb, 1);
        number.setTypeface(null, Typeface.BOLD);
        labels.addView(number, new LayoutParams(0, -2, 1f));
        status = field("episode-card-status", 11, 0xff93dbbd, 1);
        status.setTypeface(null, Typeface.BOLD);
        labels.addView(status);
        title = field("episode-preview-title", 15, Color.WHITE, 1);
        title.setTypeface(null, Typeface.BOLD);
        body.addView(title, new LayoutParams(-1, -2));
        summary = field("episode-preview-summary", SUMMARY_SP, 0xffcdd5df, 2);
        summary.setMinLines(2);
        body.addView(summary, new LayoutParams(-1, -2));
        applyStyle(false);
    }

    @Override
    protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        super.onSizeChanged(width, height, oldWidth, oldHeight);
        if (status != null && width != oldWidth) status.setMaxWidth(width / 3);
    }

    private TextView field(String tag, float sp, int color, int lines) {
        TextView view = host.text("", sp, color);
        view.setTag(tag);
        view.setIncludeFontPadding(false);
        view.setMaxLines(lines);
        view.setEllipsize(TextUtils.TruncateAt.END);
        view.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        return view;
    }

    /** 绑定分集文字并清理上一集的资料任务 */
    void bindEpisode(
            Cms.Episode next,
            TvSeriesScraper.ScrapedEpisode nextScraped,
            String numberLabel,
            String watchStatus) {
        dropResources();
        episode = next;
        scraped = nextScraped;
        label =
                numberLabel == null || numberLabel.trim().isEmpty()
                        ? next == null || next.name == null ? "" : next.name.trim()
                        : numberLabel.trim();
        statusLabel = watchStatus == null ? "" : watchStatus.trim();
        info = TvEpisodeMetadata.fromSource(next);
        ticket = host.generation;
        lookedUp = false;
        retryMetadataAt = 0;
        metadataAttempts = 0;
        status.setText(statusLabel);
        status.setVisibility(statusLabel.isEmpty() ? GONE : VISIBLE);
        presentText();
        applyStyle(hasFocus());
        if (viewport != null) viewport.schedule();
    }

    Cms.Episode focusedEpisode() {
        return hasFocus() ? episode : null;
    }

    Cms.Episode boundEpisode() {
        return episode;
    }

    boolean hasEpisodeOverview() {
        return info != null && !info.overview.isEmpty();
    }

    private void applyStyle(boolean focus) {
        GradientDrawable panel = new GradientDrawable();
        panel.setCornerRadius(host.dp(8));
        panel.setColor(focus ? 0xff263e4b : 0xff1c2732);
        panel.setStroke(
                Math.max(1, host.dp(focus ? 3 : 1)),
                focus ? 0xff8fe7cf : !statusLabel.isEmpty() ? 0xff668f81 : 0xff43505d);
        setBackground(panel);
    }

    static boolean inWarmRow(int displayOffset, int columns) {
        return displayOffset >= 0 && displayOffset < Math.min(4, columns);
    }

    void warmFirstRowMetadata() {
        warmFirstRow = true;
    }

    private boolean onScreen() {
        return getLocalVisibleRect(visibleBounds) && !visibleBounds.isEmpty();
    }

    private boolean inMetadataRange() {
        if (!isAttachedToWindow()
                || getWindowVisibility() != VISIBLE
                || !hasWindowFocus()
                || !isShown()
                || getWidth() <= 0
                || getHeight() <= 0) return false;
        if (onScreen()) return true;
        if (!warmFirstRow || host.privateMode || host.switchingPrivacy) return false;
        // The hero is still visible above the row. A row that was scrolled past is released.
        getLocationOnScreen(screenPosition);
        getWindowVisibleDisplayFrame(visibleBounds);
        return !visibleBounds.isEmpty() && screenPosition[1] >= visibleBounds.bottom;
    }

    /** 仅为可见卡片加载分集文字，离开视口时取消任务 */
    private void updateVisibility() {
        if (episode == null || ticket != host.generation || !inMetadataRange()) {
            if (loadingMetadata) dropResources();
            return;
        }
        loadingMetadata = true;
        startLookup();
        scheduleMetadataRetry();
    }

    private void scheduleMetadataRetry() {
        if (!lookedUp
                || info == null
                || !info.temporarilyUnavailable
                || metadataAttempts != 1
                || retryMetadataPosted) return;
        retryMetadataPosted = true;
        clock.postAtTime(retryMetadata, retryMetadataAt);
    }

    private boolean current(int id) {
        return id == epoch
                && loadingMetadata
                && episode != null
                && ticket == host.generation
                && inMetadataRange();
    }

    /** 加载缺失的分集文字资料，不为画面请求额外资源 */
    private void startLookup() {
        if (!current(epoch) || lookedUp || lookup != null || waitingForLookupSlot) return;
        // 已有小结时不再为获取画面而补查元数据。
        if (!info.overview.isEmpty()) {
            lookedUp = true;
            return;
        }
        final int id = epoch;
        final Cms.Episode selected = episode;
        final TvSeriesScraper.ScrapedEpisode identity = scraped;
        try {
            lookup =
                    LOOKUPS.submit(
                            () -> {
                                TvEpisodeMetadata resolved =
                                        TvEpisodeMetadata.resolve(
                                                host, site, video, selected, identity);
                                clock.post(
                                        () -> {
                                            if (id != epoch) return;
                                            lookup = null;
                                            if (!current(id)) return;
                                            lookedUp = true;
                                            boolean publicAllowed =
                                                    TvEpisodeMetadata.externalAllowed(
                                                            host.privateMode,
                                                            host.switchingPrivacy,
                                                            host.prefs.getBoolean(
                                                                    Prefs.TV_EPISODE_METADATA,
                                                                    true),
                                                            site);
                                            if (publicAllowed) info = resolved.withFallback(info);
                                            else if (site != null
                                                    && site.api != null
                                                    && site.api.startsWith(
                                                            com.pilipala.emby.EmbyLibrary.PREFIX))
                                                info = resolved;
                                            else info = TvEpisodeMetadata.fromSource(selected);
                                            if (!host.privateMode
                                                    && !host.switchingPrivacy
                                                    && android.util.Log.isLoggable(
                                                            "MarcoDetailPerf",
                                                            android.util.Log.DEBUG))
                                                android.util.Log.d(
                                                        "MarcoDetailPerf",
                                                        "episode_meta kind="
                                                                + mediaKind(selected)
                                                                + " facts="
                                                                + !info.broadcastFacts.isEmpty()
                                                                + " overview="
                                                                + !info.overview.isEmpty()
                                                                + " still="
                                                                + !info.stillUrl.isEmpty()
                                                                + " temporary="
                                                                + info.temporarilyUnavailable);
                                            if (resolved.temporarilyUnavailable)
                                                retryMetadataAt =
                                                        SystemClock.uptimeMillis() + 50000L;
                                            scheduleMetadataRetry();
                                            presentText();
                                        });
                            });
            metadataAttempts++;
            presentText();
        } catch (RejectedExecutionException full) {
            waitingForLookupSlot = true;
            clock.postDelayed(retryLookup, 350);
        }
    }

    static String mediaKind(Cms.Episode item) {
        if (item == null || item.url == null) return "none";
        try {
            java.net.URI uri = java.net.URI.create(item.url);
            String scheme = uri.getScheme();
            if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))
                return "indirect";
            String path = uri.getPath().toLowerCase(java.util.Locale.ROOT);
            if (path.endsWith(".m3u8")) return "hls";
            if (path.endsWith(".mp4") || path.endsWith(".m4v")) return "file";
            return "web";
        } catch (RuntimeException invalid) {
            return "indirect";
        }
    }

    /** 分集小结缺失并正在请求时显示局部动画，已有小结直接展示 */
    private void presentText() {
        String displayNumber = numberLabel(label, episode, scraped);
        String official = info.title;
        if (official.isEmpty() && scraped != null) official = scraped.episodeTitle;
        if (official.isEmpty() && !label.equals(displayNumber)) official = label;
        official = distinctTitle(displayNumber, official);
        boolean distinct = !official.isEmpty();
        number.setText(displayNumber);
        title.setText(distinct ? official : "");
        title.setVisibility(distinct ? VISIBLE : GONE);
        String plot = synopsisText(info, !lookedUp, metadataAttempts);
        BrandLogoLoaderView.setInline(summary, !lookedUp && info.overview.isEmpty());
        if (!TextUtils.equals(summary.getText(), plot)) summary.setText(plot);
        setContentDescription(
                episodeHeading(displayNumber, official)
                        + (statusLabel.isEmpty() ? "" : "，" + statusLabel)
                        + "，"
                        + summary.getText());
    }

    static String synopsisText(TvEpisodeMetadata info, boolean loading, int attempts) {
        if (!info.overview.isEmpty()) return info.overview;
        if (!loading && !info.broadcastFacts.isEmpty()) {
            String facts = info.broadcastFacts.replace(" · ", "\n");
            return facts
                    + (facts.contains("\n") ? " · " : "\n")
                    + (info.temporarilyUnavailable ? "简介暂不可用" : "暂无小结");
        }
        if (loading) return attempts > 1 ? "正在重试分集资料…" : "正在加载分集资料…";
        if (info.temporarilyUnavailable) return attempts < 2 ? "分集资料暂未加载，稍后重试" : "分集资料暂不可用，可重新进入重试";
        return "暂无本集小结";
    }

    static String numberLabel(
            String label, Cms.Episode ep, TvSeriesScraper.ScrapedEpisode scraped) {
        if (scraped != null
                && !scraped.episodeTitle.isEmpty()
                && label.equals(scraped.cleanDisplayLabel + " · " + scraped.episodeTitle)) {
            return scraped.cleanDisplayLabel;
        }
        // Some structured sources put the episode title in the visible name and carry its number
        // separately.
        if (ep != null && ep.details != null && (scraped == null || scraped.episodeNumber <= 0)) {
            int episode = ep.details.optInt("episode_number", -1);
            int season = ep.details.optInt("season_number", -1);
            if (episode > 0 && episode <= 9999 && season >= -1 && season <= 999) {
                if (season == 0) return "特别篇 " + episode;
                return (season > 1 ? "第" + season + "季 · " : "") + "第" + episode + "集";
            }
        }
        return label;
    }

    private static final String ORDINAL = "([0-9]{1,4}|[零〇一二两三四五六七八九十百千]{1,7})";
    private static final java.util.regex.Pattern NUMBER_ONLY =
            java.util.regex.Pattern.compile(
                    "(?i)^(?:(?:第"
                            + ORDINAL
                            + "季|s([0-9]{1,3}))[·:：.-]?)?"
                            + "(?:第"
                            + ORDINAL
                            + "[集话話]|(?:episode|ep|e)?([0-9]{1,4}))$");

    private static int ordinal(String raw) {
        if (raw == null) return -1;
        if (raw.charAt(0) >= '0' && raw.charAt(0) <= '9') return Integer.parseInt(raw);
        return TvSeriesScraper.parseChineseNumeral(raw);
    }

    /** Match only a whole ordinal. A real title containing an episode number is retained. */
    private static int[] bareNumber(String text) {
        java.util.regex.Matcher found = NUMBER_ONLY.matcher(text.replaceAll("[\\s　]+", ""));
        if (!found.matches()) return null;
        int season = ordinal(found.group(1) != null ? found.group(1) : found.group(2));
        int episode = ordinal(found.group(3) != null ? found.group(3) : found.group(4));
        return episode > 0 ? new int[] {season, episode} : null;
    }

    static String distinctTitle(String label, String official) {
        String extra = official == null ? "" : official.trim();
        if (extra.isEmpty() || label.equals(extra)) return "";
        int[] number = bareNumber(label), other = bareNumber(extra);
        if (number != null && other != null) {
            boolean same = number[1] == other[1] && (other[0] == -1 || number[0] == other[0]);
            return same ? "" : extra;
        }
        return label.contains(extra) ? "" : extra;
    }

    static String episodeHeading(String label, String officialTitle) {
        String name = label == null ? "" : label.trim();
        String extra = distinctTitle(name, officialTitle);
        return name.isEmpty() ? extra : extra.isEmpty() ? name : name + " · " + extra;
    }

    /** 取消分集资料任务，释放卡片离屏后的后台工作 */
    private void dropResources() {
        ++epoch;
        loadingMetadata = false;
        clock.removeCallbacksAndMessages(null);
        retryMetadataPosted = false;
        waitingForLookupSlot = false;
        if (lookup != null) {
            metadataAttempts = Math.max(0, metadataAttempts - 1);
            lookup.cancel(true);
            if (lookup instanceof Runnable) LOOKUPS.remove((Runnable) lookup);
            lookup = null;
        }
    }

    @Override
    protected void onFocusChanged(boolean focus, int direction, Rect previous) {
        super.onFocusChanged(focus, direction, previous);
        if (host != null) applyStyle(focus);
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        View root = getRootView();
        viewport = VIEWPORTS.get(root);
        if (viewport == null) {
            viewport = new Viewport(root);
            VIEWPORTS.put(root, viewport);
        }
        viewport.cards.add(this);
        viewport.schedule();
    }

    @Override
    protected void onDetachedFromWindow() {
        if (viewport != null) {
            viewport.remove(this);
            viewport = null;
        }
        dropResources();
        super.onDetachedFromWindow();
    }

    @Override
    public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        if (viewport == null) return;
        if (focus) viewport.schedule();
        else if (loadingMetadata) dropResources();
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        if (viewport == null) return;
        if (visibility == VISIBLE) viewport.schedule();
        else if (loadingMetadata) dropResources();
    }
}
