package com.pilipala.marcomovie;

import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.Button;
import java.util.List;

/** 详情页和播放中选集共用的紧凑集数按钮，不展示分集资料 */
final class TvCompactEpisodeGrid {
    final int columns;
    final int gravity;
    final int minHeightDp;

    private TvCompactEpisodeGrid(int columns) {
        this.columns = columns;
        gravity = Gravity.CENTER;
        minHeightDp = 40;
    }

    /** 按可用宽度与实际标签文字分列，长日期期数适当加宽，超长名称允许换行 */
    static TvCompactEpisodeGrid forPage(
            MainActivity host,
            int widthPx,
            TvSeriesScraper.ScrapedLine line,
            List<Integer> order,
            int start,
            int end) {
        android.graphics.Paint text = new android.graphics.Paint();
        text.setTypeface(Typeface.DEFAULT_BOLD);
        text.setTextSize(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_SP, 14f, host.getResources().getDisplayMetrics()));
        float longest = 0;
        for (int i = start; i < end; i++) {
            TvSeriesScraper.ScrapedEpisode episode = line.atSourceIndex(order.get(i));
            longest = Math.max(longest, text.measureText(label(episode, episode == null ? "" : episode.rawName)));
        }
        // 普通集数保持小按钮；宽度封顶后依靠多行容纳特殊长名称。
        int cardWidth = Math.max(host.dp(80), Math.min(host.dp(160), (int) Math.ceil(longest) + host.dp(24)));
        int gap = 2 * host.dp(5);
        return new TvCompactEpisodeGrid(Math.max(1, (widthPx + gap) / (cardWidth + gap)));
    }

    /** 只保留集数、期数及区分花絮的必要标签，不附加分集标题和规格 */
    static String label(TvSeriesScraper.ScrapedEpisode episode, String fallback) {
        if (episode == null) return fallback;
        // 日期式期号可能超过刮削器支持的集数位数，完整保留原始标识。
        if (episode.rawName.matches("第[0-9]{6,}期.*")) return episode.rawName;
        // 普通集数复用编号格式化，避免详情标题或重复资源后缀混入按钮文案。
        if (!episode.isSpecial && episode.episodeNumber > 0 && episode.dateKey.isEmpty())
            return TvSeriesScraper.formatEpisodeBadge(episode.season, episode.episodeNumber,
                    episode.endEpisodeNumber, episode.season > 1, episode.isVarietyPeriod,
                    episode.partTag, episode.variantTag);
        return episode.cleanDisplayLabel.isEmpty() ? fallback : episode.cleanDisplayLabel;
    }

    /** 创建仅含集数标签的按钮，长名称自然换行且保持完整可读 */
    Button button(
            MainActivity host,
            String tag,
            String label,
            boolean bookmarked,
            Runnable action) {
        Button button = host.button(label, tag, action);
        button.setContentDescription(label);
        button.setSingleLine(false);
        button.setMaxLines(6);
        button.setEllipsize(null);
        button.setIncludeFontPadding(false);
        button.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        button.setLineSpacing(host.dp(2.5f), 1.06f);
        button.setGravity(gravity);
        button.setMinHeight(host.dp(minHeightDp));
        button.setMinimumHeight(host.dp(minHeightDp));
        styleAppleEpisodeCard(host, button, false, bookmarked);
        return button;
    }

    /** 保留焦点和上次观看的颜色反馈，不添加额外状态文字 */
    static void styleAppleEpisodeCard(
            MainActivity a, Button b, boolean focused, boolean activeBookmark) {
        FocusMotion.unclipAncestors(b);
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        d.setCornerRadius(a.dp(13));
        if (focused) {
            d.setColor(0xfff5f5f7);
            d.setStroke(Math.max(1, a.dp(1)), 0xffffffff);
            b.setTextColor(0xff0b0e14);
            b.setTypeface(null, Typeface.BOLD);
            float scale = a.reduced ? 1f : 1.03f;
            b.animate().scaleX(scale).scaleY(scale).setDuration(a.reduced ? 0 : 130).start();
        } else if (activeBookmark) {
            d.setColor(0x340a84ff);
            d.setStroke(Math.max(1, a.dp(1)), 0x883898ff);
            b.setTextColor(0xfff5f5f7);
            b.setTypeface(null, Typeface.BOLD);
            b.animate().scaleX(1f).scaleY(1f).setDuration(a.reduced ? 0 : 130).start();
        } else {
            d.setColor(0x1effffff);
            d.setStroke(Math.max(1, a.dp(1)), 0x20ffffff);
            b.setTextColor(0xedf5f5f7);
            b.setTypeface(null, Typeface.NORMAL);
            b.animate().scaleX(1f).scaleY(1f).setDuration(a.reduced ? 0 : 130).start();
        }
        b.setBackground(d);
        b.setPadding(a.dp(10), a.dp(8), a.dp(10), a.dp(8));
    }
}
