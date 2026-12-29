package com.pilipala.marcomovie;

import android.util.TypedValue;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * In-player line, quality, and aggregated same-title source switcher for TV playback and {@link
 * MiniDetails}, preserving the active playback timestamp via {@link MainActivity#changeEpisode}
 * without exiting playback to global search.
 */
final class TvInPlayerSourceSwitcher {

    static final class TargetResolution {
        final Cms.Line line;
        final Cms.Episode episode;
        final int resumePosMs;

        TargetResolution(Cms.Line line, Cms.Episode episode, int resumePosMs) {
            this.line = line;
            this.episode = episode;
            this.resumePosMs = Math.max(0, resumePosMs);
        }
    }

    private static final AtomicInteger DIALOG_GENERATION = new AtomicInteger(0);

    private static final AtomicInteger SOURCE_SELECTION = new AtomicInteger();

    private TvInPlayerSourceSwitcher() {}

    static TargetResolution resolveInPlaceSourceTarget(
            String seriesTitle,
            Cms.Video targetVideo,
            String preferredLine,
            Cms.Line fromLine,
            Cms.Episode fromEpisode,
            SeriesScrapeStore.OverrideRecord targetOv,
            SeriesScrapeStore.OverrideRecord fromOv,
            int currentPosMs) {
        if (targetVideo == null || targetVideo.lines == null || targetVideo.lines.isEmpty()) {
            return null;
        }
        int lineIdx =
                TvDetailHost.readyLineIndex(
                        targetVideo.lines,
                        SourcePreferences.matchPreferredLineIndex(
                                targetVideo.lines, preferredLine));
        for (int offset = 0; offset < targetVideo.lines.size(); offset++) {
            Cms.Line line = targetVideo.lines.get((lineIdx + offset) % targetVideo.lines.size());
            Cms.Episode ep =
                    matchingReadyEpisode(
                            seriesTitle, line, targetOv, fromLine, fromEpisode, fromOv);
            if (ep != null) return new TargetResolution(line, ep, Math.max(0, currentPosMs));
        }
        return null;
    }

    private static Cms.Episode matchingReadyEpisode(
            String title,
            Cms.Line line,
            SeriesScrapeStore.OverrideRecord targetOv,
            Cms.Line fromLine,
            Cms.Episode from,
            SeriesScrapeStore.OverrideRecord fromOv) {
        if (line == null || Cms.pendingLine(line) || line.episodes.isEmpty()) return null;
        Cms.Episode preferred =
                TvSeriesScraper.findMatchingEpisodeAcrossSources(
                        title, line, targetOv, fromLine, from, fromOv);
        int expected = from == null ? -1 : TvSeriesScraper.extractEpisodeNumber(from.name);
        int season = from == null ? -1 : TvSeriesScraper.extractSeasonNumber(from.name);
        if (eligibleEpisode(preferred, expected, season)) return preferred;
        for (Cms.Episode e : line.episodes) if (eligibleEpisode(e, expected, season)) return e;
        return null;
    }

    private static boolean eligibleEpisode(Cms.Episode ep, int expected, int season) {
        if (ep == null || Cms.pendingLinkNotice(ep.name) || !Cms.hasEpisodeTarget(ep.url))
            return false;
        if (expected > 0 && TvSeriesScraper.extractEpisodeNumber(ep.name) != expected) return false;
        int targetSeason = TvSeriesScraper.extractSeasonNumber(ep.name);
        return season <= 0 || targetSeason <= 0 || targetSeason == season;
    }

    /** 播放详情中的换源入口仅在开发者选项开启时显示 */
    static Button buildMiniSwitchButton(MainActivity a, PlaybackControls controls) {
        Button btn =
                DetailScreen.glassNavButton(
                        a,
                        "⇄ 换源/线路",
                        "mini-switch-source",
                        false,
                        () -> chooseLineOrSource(a, controls, null));
        // GONE 同时移除布局占位和遥控器焦点，不影响常规选集线路入口。
        btn.setVisibility(SettingsScreen.developerEnabled(a) ? View.VISIBLE : View.GONE);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        btn.setPadding(a.dp(18), a.dp(10), a.dp(18), a.dp(10));
        return btn;
    }

    static void chooseLineOrSource(
            final MainActivity a, final PlaybackControls controls, final Runnable onCancelBack) {
        chooseLineOrSourceInternal(a, controls, onCancelBack, false);
    }

    /** 换源菜单在扫描时显示等待，命中或全部返回后结束 */
    private static void chooseLineOrSourceInternal(
            final MainActivity a,
            final PlaybackControls controls,
            final Runnable onCancelBack,
            final boolean explicitScanning) {
        if (a == null || controls == null) return;
        final int openGen = DIALOG_GENERATION.incrementAndGet();
        final Cms.Site site = controls.site;
        final Cms.Video video = controls.video;
        final Cms.Episode resolved = controls.resolved;

        org.json.JSONArray qualities =
                resolved != null && resolved.media != null
                        ? resolved.media.optJSONArray("qualities")
                        : null;
        int qCount = qualities != null && qualities.length() > 1 ? qualities.length() : 0;
        List<String> videoTracks =
                (a.player != null && a.prepared)
                        ? a.player.trackLabels(2)
                        : Collections.emptyList();
        int vTrackMenuCount = videoTracks.size() > 1 ? videoTracks.size() + 1 : 0;
        boolean isLiveMode = site != null && "live".equals(site.key);
        boolean canCrossSource =
                video != null
                        && video.title != null
                        && !video.title.trim().isEmpty()
                        && !isLiveMode;
        boolean canEpg = isLiveMode && a.liveSession != null && a.liveSession.index >= 0;
        int lineCount = video != null && video.lines != null ? video.lines.size() : 0;

        List<TvDetailHost.SourceCandidate> altSources = new ArrayList<>();
        if (canCrossSource) {
            Set<String> listedSites = new HashSet<>();
            String curSiteKey = site != null && site.key != null ? site.key : "";
            for (TvDetailHost.SourceCandidate c :
                    TvDetailHost.getCachedAggregatedSources(a, video)) {
                if (c != null
                        && c.site != null
                        && !Objects.equals(curSiteKey, c.site.key)
                        && listedSites.add(c.site.key)) {
                    altSources.add(c);
                }
            }
        }

        if (lineCount == 0 && qCount == 0 && vTrackMenuCount == 0 && !canCrossSource && !canEpg) {
            controls.message("此内容只有当前地址。", onCancelBack);
            return;
        }

        int groupCount =
                (lineCount > 0 ? 1 : 0)
                        + ((qCount > 0 || vTrackMenuCount > 0) ? 1 : 0)
                        + (canEpg ? 1 : 0)
                        + (canCrossSource ? 1 : 0);
        boolean useHeaders = groupCount > 1;
        List<PlayerBubble.Row> rows = new ArrayList<>();
        int nextActionIdx = 0;

        // 1. 本片线路
        final int curLineIdx = controls.lineIndex();
        final int lineStart = nextActionIdx;
        if (lineCount > 0) {
            if (useHeaders) rows.add(PlayerBubble.Row.header("本片线路"));
            for (int i = 0; i < lineCount; i++) {
                boolean active = (i == curLineIdx);
                Cms.Line l = video.lines.get(i);
                String name =
                        l != null
                                ? TvSeriesScraper.cleanLineDisplayName(l.getDisplayName())
                                : ("线路 " + (i + 1));
                if (name.isEmpty()) name = "线路 " + (i + 1);
                String quality = TvSeriesScraper.extractLineAndSourceQualityTag("", "", l);
                int epCnt = l != null && l.episodes != null ? l.episodes.size() : 0;
                StringBuilder label = new StringBuilder(name);
                if (!quality.isEmpty()) label.append(" · ").append(quality);
                if (epCnt > 1) label.append(" · ").append(epCnt).append("集");
                if (active) label.append("（当前）");
                rows.add(PlayerBubble.Row.item(nextActionIdx++, label.toString(), active));
            }
        }

        // 2. 清晰度 / 视频轨
        final int qStart = nextActionIdx;
        int currentQualityIdx =
                resolved != null && resolved.media != null
                        ? resolved.media.optInt("_qualityIdx", 0)
                        : 0;
        if (qCount > 0 || vTrackMenuCount > 0) {
            if (useHeaders) rows.add(PlayerBubble.Row.header("清晰度 / 视频轨"));
        }
        String qPrefix = isLiveMode ? "直播源 · " : "画质 · ";
        for (int q = 0; q < qCount; q++) {
            org.json.JSONObject qObj = qualities.optJSONObject(q);
            String qName = qObj != null ? qObj.optString("name", "线路 " + (q + 1)) : "线路 " + (q + 1);
            boolean activeQ = (q == currentQualityIdx);
            rows.add(
                    PlayerBubble.Row.item(
                            nextActionIdx++, qPrefix + qName + (activeQ ? "（当前）" : ""), activeQ));
        }
        final int vTrackStart = nextActionIdx;
        if (vTrackMenuCount > 0) {
            boolean anyChecked = false;
            for (String vt : videoTracks) {
                if (vt != null && vt.startsWith("✓")) {
                    anyChecked = true;
                    break;
                }
            }
            rows.add(PlayerBubble.Row.item(nextActionIdx++, "视频轨 · 自动优选画质", !anyChecked));
            for (String vt : videoTracks) {
                boolean checked = vt != null && vt.startsWith("✓");
                String clean = vt == null ? "" : vt.replaceFirst("^✓\\s*", "");
                rows.add(PlayerBubble.Row.item(nextActionIdx++, "视频轨 · " + clean, checked));
            }
        }

        final int epgIndex = canEpg ? nextActionIdx : -1;
        if (canEpg) {
            if (useHeaders) rows.add(PlayerBubble.Row.header("直播节目单"));
            rows.add(PlayerBubble.Row.item(nextActionIdx++, "节目单与回看 (EPG)", false));
        }

        // 3. 同名其他片源 (原地无缝切换并续接当前进度)
        final int altStart = nextActionIdx;
        final int altCount = altSources.size();
        int scanMoreIdx = -1;
        int crossSearchIdx = -1;
        if (canCrossSource) {
            if (useHeaders) rows.add(PlayerBubble.Row.header("同名其他片源（保持进度原地切换）"));
            for (int i = 0; i < altCount; i++) {
                TvDetailHost.SourceCandidate cand = altSources.get(i);
                rows.add(PlayerBubble.Row.item(nextActionIdx++, formatAltSourceRow(cand), false));
            }
            scanMoreIdx = nextActionIdx++;
            rows.add(
                    PlayerBubble.Row.item(
                            scanMoreIdx,
                            altCount == 0 ? "↻ 后台并发搜索同名片源" : "↻ 刷新 / 扫描更多同名片源",
                            false));
            crossSearchIdx = nextActionIdx++;
            rows.add(PlayerBubble.Row.item(crossSearchIdx, "🔍 离开播放去全局搜索 · " + video.title, false));
        }

        int initialFocus;
        if (lineCount > 0) {
            initialFocus = lineStart + Math.max(0, Math.min(lineCount - 1, curLineIdx));
        } else if (qCount > 0) {
            initialFocus = qStart + Math.max(0, Math.min(qCount - 1, currentQualityIdx));
        } else if (vTrackMenuCount > 0) {
            initialFocus = vTrackStart;
        } else if (altCount > 0) {
            initialFocus = altStart;
        } else {
            initialFocus = 0;
        }

        final int finalVTrackMenuCount = vTrackMenuCount;
        final int finalQCount = qCount;
        final org.json.JSONArray finalQualities = qualities;
        final int finalScanMoreIdx = scanMoreIdx;
        final int finalCrossSearchIdx = crossSearchIdx;

        String panelTitle =
                altCount > 0
                        ? "换源 / 线路 / 画质"
                        : ((lineCount > 0 && (qCount > 0 || vTrackMenuCount > 0))
                                ? "线路 / 画质"
                                : (lineCount > 0 ? "线路与换源" : "清晰度 / 片源"));
        controls.showStructuredBubble(
                panelTitle,
                "",
                rows,
                initialFocus,
                i -> {
                    final int selection = SOURCE_SELECTION.incrementAndGet();
                    if (epgIndex >= 0 && i == epgIndex) {
                        LiveController.showEpgAndCatchupDialog(a);
                        return;
                    }
                    if (finalScanMoreIdx >= 0 && i == finalScanMoreIdx) {
                        chooseLineOrSourceInternal(a, controls, onCancelBack, true);
                        return;
                    }
                    if (finalCrossSearchIdx >= 0 && i == finalCrossSearchIdx) {
                        PlaybackControls.clearSleepTimerOnLeave();
                        a.leavePlayback();
                        a.crossSearch(Cms.searchTitle(video));
                        return;
                    }
                    if (altCount > 0 && i >= altStart && i < altStart + altCount) {
                        TvDetailHost.SourceCandidate picked = altSources.get(i - altStart);
                        switchToSourceInPlace(a, controls, picked, selection);
                        return;
                    }
                    if (finalVTrackMenuCount > 0
                            && i >= vTrackStart
                            && i < vTrackStart + finalVTrackMenuCount) {
                        int vtChoice = i - vTrackStart;
                        if (a.player != null && a.prepared) {
                            a.player.selectTrack(2, vtChoice == 0 ? -1 : vtChoice - 1);
                            a.toast(vtChoice == 0 ? "已切换为自动优选画质" : "已锁定所选视频画质轨道");
                        }
                        return;
                    }
                    int qChoice = i - qStart;
                    if (qChoice >= 0 && qChoice < finalQCount && finalQualities != null) {
                        org.json.JSONObject qObj = finalQualities.optJSONObject(qChoice);
                        if (qObj != null) {
                            String nextUrl = qObj.optString("url", "");
                            if (!nextUrl.isEmpty()) {
                                try {
                                    resolved.media.put("_qualityIdx", qChoice);
                                } catch (Exception ignored) {
                                }
                                PlaybackController.applyCandidateHeaders(site, resolved, qObj);
                                a.resumeAt =
                                        !isLiveMode && a.prepared && a.player != null
                                                ? a.player.getCurrentPosition()
                                                : 0;
                                PlaybackControls.markSleepTimerInPlaceSwitch();
                                if (LiveQualityPolicy.isEmbyLiveUrl(nextUrl)) {
                                    LiveController.playEmbyLiveAsync(
                                            a, site, video, resolved, nextUrl);
                                } else {
                                    resolved.url = LocalProxy.rewrite(nextUrl);
                                    a.playerPage(site, video, resolved);
                                }
                            }
                        }
                        return;
                    }
                    int lineIdx = i - lineStart;
                    if (lineIdx >= 0 && lineIdx < lineCount) {
                        Cms.Line line = video.lines.get(lineIdx);
                        if (line != null && line.episodes != null && !line.episodes.isEmpty()) {
                            Cms.Episode prevEp =
                                    a.activeEpisode != null ? a.activeEpisode : resolved;
                            SeriesScrapeStore.OverrideRecord ov =
                                    SeriesScrapeStore.load(
                                            a, site != null ? site.key : "", video.id, video.title);
                            Cms.Episode matched =
                                    matchingReadyEpisode(
                                            video.title, line, ov, a.activeLine, prevEp, ov);
                            if (matched == null) {
                                a.toast("这条线路没有当前可播剧集，已保持当前播放");
                                return;
                            }
                            String prevName =
                                    prevEp != null && prevEp.name != null ? prevEp.name.trim() : "";
                            String nextName =
                                    matched != null && matched.name != null
                                            ? matched.name.trim()
                                            : "";
                            if (!nextName.isEmpty() && !nextName.equalsIgnoreCase(prevName)) {
                                a.toast("已切至 " + line.getDisplayName() + " · " + nextName);
                            }
                            int resumePos = currentResumePos(a, isLiveMode, 0);
                            PlaybackControls.markSleepTimerInPlaceSwitch();
                            a.changeEpisode(site, video, line, matched, resumePos);
                        }
                    }
                },
                "",
                true,
                onCancelBack);
        if (canCrossSource && (altCount == 0 || explicitScanning)) {
            TextView scan = controls.showOptionLoading(scanMoreIdx);
            warmSourcesInBackground(
                    a,
                    site,
                    video,
                    () -> {
                        if (controls.dialogOpen
                                && controls.activeDialog != null
                                && DIALOG_GENERATION.get() == openGen) {
                            chooseLineOrSource(a, controls, onCancelBack);
                        }
                    },
                    () -> {
                        BrandLogoLoaderView.setInline(scan, false);
                        scan.setText(altCount == 0 ? "未找到其他同名片源 · 重试" : "没有更多同名片源 · 重试");
                    });
        }
    }

    private static String formatAltSourceRow(TvDetailHost.SourceCandidate cand) {
        if (cand == null || cand.site == null) return "";
        StringBuilder sb = new StringBuilder();
        sb.append(cand.site.name);
        if (cand.qualityTag != null && !cand.qualityTag.isEmpty()) {
            sb.append(" · ").append(cand.qualityTag);
        }
        if (cand.deliveryTag != null && !cand.deliveryTag.isEmpty()) {
            sb.append(" · ").append(cand.deliveryTag);
        }
        int eps = cand.episodeCount();
        if (eps > 0) {
            sb.append(" · ").append(eps).append("集");
        } else if (cand.effectiveVideo() != null
                && cand.effectiveVideo().remarks != null
                && !cand.effectiveVideo().remarks.trim().isEmpty()) {
            sb.append(" · ").append(cand.effectiveVideo().remarks.trim());
        }
        if (cand.latencyMs > 0) {
            sb.append(" · ").append(cand.latencyMs).append("ms");
        }
        return sb.toString();
    }

    private static int currentResumePos(MainActivity a, boolean isLiveMode, int fallbackMs) {
        if (isLiveMode || a == null) return 0;
        if (a.prepared && a.player != null) {
            int pos = a.player.getCurrentPosition();
            if (pos > 0) return pos;
        }
        return Math.max(0, fallbackMs);
    }

    private static void switchToSourceInPlace(
            final MainActivity a,
            final PlaybackControls controls,
            final TvDetailHost.SourceCandidate picked,
            final int selection) {
        if (a == null || controls == null || picked == null || picked.site == null) return;
        List<TvDetailHost.SourceCandidate> attempts = new ArrayList<>();
        attempts.add(picked);
        for (TvDetailHost.SourceCandidate other :
                TvDetailHost.getCachedAggregatedSources(a, controls.video)) {
            if (attempts.size() >= TvDetailHost.MAX_MATCHES_PER_SITE) break;
            if (other.site.key.equals(picked.site.key) && !other.key().equals(picked.key()))
                attempts.add(other);
        }
        final int ticket = a.generation, session = a.playbackSessionId, epoch = a.engineEpoch;
        final TvSearchContext context = new TvSearchContext(a.config, a.privateMode, epoch);
        final Cms.Video fromVideo = controls.video;
        final Cms.Line fromLine = a.activeLine;
        final Cms.Episode fromEpisode =
                a.activeEpisode != null ? a.activeEpisode : controls.resolved;
        final Cms.Site fromSite = controls.site;
        final String title = fromVideo.title;
        final SeriesScrapeStore.OverrideRecord fromOv =
                fromSite == null
                        ? null
                        : SeriesScrapeStore.load(a, fromSite.key, fromVideo.id, title);
        final String preferred = a.prefs != null ? a.prefs.getString(Prefs.PREFERRED_LINE, "") : "";
        final int position = currentResumePos(a, false, a.resumeAt);
        new Object() {
            int index;

            boolean current() {
                return selection == SOURCE_SELECTION.get()
                        && ticket == a.generation
                        && session == a.playbackSessionId
                        && context.matches(a.config, a.privateMode, a.engineEpoch)
                        && !a.isFinishing()
                        && a.current != null
                        && a.current.player;
            }

            void next() {
                if (!current()) return;
                if (index == attempts.size()) {
                    a.toast("「" + picked.site.name + "」没有当前可播剧集，已保持当前播放");
                    return;
                }
                TvDetailHost.SourceCandidate c = attempts.get(index++);
                if (Cms.hasReadyLines(c.effectiveVideo())) accept(c, c.effectiveVideo());
                else
                    a.loadDetail(
                            c.site, c.listing.id, detail -> accept(c, detail), ignored -> next());
            }

            void accept(TvDetailHost.SourceCandidate c, Cms.Video detail) {
                if (!current()) return;
                if (!TvDetailHost.detailMatchesCandidate(c, detail, attempts)
                        || !TvDetailHost.sameEdition(fromVideo, detail)
                        || !Cms.hasReadyLines(detail)) {
                    next();
                    return;
                }
                TvDetailHost.mergeListingFallback(detail, c.listing);
                SeriesScrapeStore.OverrideRecord ov =
                        SeriesScrapeStore.load(a, c.site.key, detail.id, detail.title);
                if (ov != null) TvSeriesScrapeDialog.applyOverrideToVideo(detail, ov);
                int pos = currentResumePos(a, false, position);
                TargetResolution res =
                        resolveInPlaceSourceTarget(
                                title, detail, preferred, fromLine, fromEpisode, ov, fromOv, pos);
                if (res == null) {
                    next();
                    return;
                }
                TvDetailHost.publishAggregatedSource(
                        epoch, title, fromVideo, c.withResolvedDetail(detail, 0L));
                PlaybackControls.markSleepTimerInPlaceSwitch();
                a.changeEpisode(c.site, detail, res.line, res.episode, res.resumePosMs);
            }
        }.next();
    }

    /** 并发搜索同名资源，所有站点均无新增或超时时也要结束等待 */
    private static void warmSourcesInBackground(
            final MainActivity a,
            final Cms.Site currentSite,
            final Cms.Video targetVideo,
            final Runnable onAnyFound,
            final Runnable onExhausted) {
        final String query = targetVideo.title.trim();
        final int cacheEpoch = a.engineEpoch;
        final TvSearchContext ctx = new TvSearchContext(a.config, a.privateMode, cacheEpoch);
        List<Cms.Site> all = TvDetailHost.collectUserSearchableSites(a);
        String excludeKey = currentSite != null ? currentSite.key : "";
        List<Cms.Site> sites =
                TvDetailHost.selectPreSearchSources(
                        all,
                        a.prefs != null ? a.prefs.getString(Prefs.SELECTED_SITE, "") : "",
                        excludeKey,
                        TvDetailHost.INLINE_PRE_SEARCH_MAX_SOURCES);
        if (sites.isEmpty()) {
            onExhausted.run();
            return;
        }
        final int[] remaining = {sites.size()};
        final Set<String> initialSiteKeys = new HashSet<>();
        for (TvDetailHost.SourceCandidate existing :
                TvDetailHost.getCachedAggregatedSources(a, targetVideo)) {
            if (existing != null && existing.site != null && existing.site.key != null) {
                initialSiteKeys.add(existing.site.key);
            }
        }
        final boolean[] notified = {false};
        final SearchCoordinator[] ref = new SearchCoordinator[1];
        SearchCoordinator.configureThreads(TvDetailHost.INLINE_PRE_SEARCH_CONCURRENCY);
        SearchCoordinator coord =
                new SearchCoordinator(
                        (s, q) -> {
                            long t0 = System.nanoTime();
                            List<Cms.Video> res =
                                    TvNativeCheckClient.fetchPage(a, ctx, s, q, 1).videos;
                            long ms =
                                    Math.max(
                                            1L,
                                            TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0));
                            List<Cms.Video> matches =
                                    TvDetailHost.rankedSiteMatches(s, targetVideo, res);
                            if (!ctx.matches(a.config, a.privateMode, a.engineEpoch))
                                return Collections.emptyList();
                            for (Cms.Video v : matches) {
                                TvDetailHost.publishAggregatedSource(
                                        cacheEpoch,
                                        query,
                                        targetVideo,
                                        new TvDetailHost.SourceCandidate(
                                                s,
                                                v,
                                                Cms.hasReadyLines(v) ? v : null,
                                                Math.max(
                                                        40,
                                                        TvCuratedHome.scoreSourceMatch(
                                                                targetVideo, v)),
                                                ms));
                            }
                            return matches;
                        },
                        (s, videos, outcome) ->
                                a.ui.post(
                                        () -> {
                                            if (a.isFinishing()
                                                    || !ctx.matches(
                                                            a.config,
                                                            a.privateMode,
                                                            a.engineEpoch)) {
                                                if (ref[0] != null) ref[0].close();
                                                if (!notified[0]) {
                                                    notified[0] = true;
                                                    onExhausted.run();
                                                }
                                                return;
                                            }
                                            if (!notified[0]) {
                                                boolean gainedNew = false;
                                                for (TvDetailHost.SourceCandidate cur :
                                                        TvDetailHost.getCachedAggregatedSources(
                                                                a, targetVideo)) {
                                                    if (cur != null
                                                            && cur.site != null
                                                            && cur.site.key != null
                                                            && !cur.site.key.equals(excludeKey)
                                                            && !initialSiteKeys.contains(
                                                                    cur.site.key)) {
                                                        gainedNew = true;
                                                        break;
                                                    }
                                                }
                                                if (gainedNew) {
                                                    notified[0] = true;
                                                    onAnyFound.run();
                                                } else if (--remaining[0] == 0) {
                                                    notified[0] = true;
                                                    onExhausted.run();
                                                }
                                            }
                                        }),
                        TvDetailHost.INLINE_PRE_SEARCH_SITE_TIMEOUT_MS,
                        TvDetailHost.INLINE_PRE_SEARCH_SESSION_TIMEOUT_MS,
                        8,
                        TvDetailHost.INLINE_PRE_SEARCH_CONCURRENCY);
        ref[0] = coord;
        coord.start(sites, query);
    }
}
