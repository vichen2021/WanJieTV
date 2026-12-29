package com.pilipala.marcomovie;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;

/** Inline TV playback. Channel browsing and management share the full-screen drawer. */
final class TvV17LiveScreen {
    static final class ReturnFocusState {
        final String sourceUrl;
        final String groupName;
        final String channelOrderKey;
        final String channelName;
        final String channelId;
        final String firstStreamUrl;

        ReturnFocusState(
                String sourceUrl,
                String groupName,
                String channelOrderKey,
                String channelName,
                String channelId,
                String firstStreamUrl) {
            this.sourceUrl = sourceUrl == null ? "" : sourceUrl.trim();
            this.groupName = groupName == null ? "" : groupName.trim();
            this.channelOrderKey = channelOrderKey == null ? "" : channelOrderKey.trim();
            this.channelName = channelName == null ? "" : channelName.trim();
            this.channelId = channelId == null ? "" : channelId.trim();
            this.firstStreamUrl = firstStreamUrl == null ? "" : firstStreamUrl.trim();
        }
    }

    static final class ReturnFocusMatch {
        final int groupIndex;
        final String groupName;
        final int channelIndex;
        final String channelOrderKey;

        ReturnFocusMatch(
                int groupIndex, String groupName, int channelIndex, String channelOrderKey) {
            this.groupIndex = groupIndex;
            this.groupName = groupName == null ? "" : groupName;
            this.channelIndex = channelIndex;
            this.channelOrderKey = channelOrderKey == null ? "" : channelOrderKey;
        }
    }

    private static volatile ReturnFocusState lastReturnFocus;

    private final MainActivity a;
    private ReturnFocusState pendingReturnFocus;

    private List<LiveCatalog.Source> sources;
    private int activeSourceIdx;
    private TvSearchContext context;
    private int loadSerial;
    private FrameLayout stage;
    private LiveBanner banner;
    private LivePreview preview;
    private LiveCatalog.Channel inspectedChannel;

    static int resolveActiveGroupIndex(
            List<LiveCatalog.Group> groups, String preferredGroupName, int fallbackIdx) {
        if (groups == null || groups.isEmpty()) return 0;
        if (preferredGroupName != null && !preferredGroupName.isEmpty()) {
            for (int i = 0; i < groups.size(); i++) {
                LiveCatalog.Group g = groups.get(i);
                if (g != null && preferredGroupName.equals(g.name)) return i;
            }
        }
        return Math.max(0, Math.min(fallbackIdx, groups.size() - 1));
    }

    static void clearReturnFocus() {
        lastReturnFocus = null;
    }

    static ReturnFocusState peekReturnFocus() {
        return lastReturnFocus;
    }

    static void rememberReturnFocus(
            String sourceUrl, String groupName, String orderKey, LiveCatalog.Channel channel) {
        if (channel == null) return;
        String streamUrl =
                channel.streams != null
                                && !channel.streams.isEmpty()
                                && channel.streams.get(0) != null
                        ? channel.streams.get(0).url
                        : "";
        lastReturnFocus =
                new ReturnFocusState(
                        sourceUrl, groupName, orderKey, channel.name, channel.id, streamUrl);
    }

    static void rememberLiveChannel(
            LiveCatalog.Source source, LiveSession session, LiveCatalog.Channel channel) {
        if (channel == null) return;
        String srcUrl = source != null && source.url != null ? source.url.trim() : "";
        ReturnFocusState prev = lastReturnFocus;
        String preferredGroup =
                prev != null && (srcUrl.isEmpty() || srcUrl.equals(prev.sourceUrl))
                        ? prev.groupName
                        : "";
        String matchedGroup = "";
        String matchedOrderKey = "";
        if (session != null && session.groups != null) {
            // Preserve the user's entry group (e.g. ★ 收藏频道) if the active channel still belongs to
            // it.
            if (!preferredGroup.isEmpty()) {
                for (LiveCatalog.Group g : session.groups) {
                    if (g != null && preferredGroup.equals(g.name)) {
                        int idx = g.channels.indexOf(channel);
                        if (idx >= 0) {
                            matchedGroup = g.name;
                            matchedOrderKey = LivePreferences.channelOrderKeyAt(g.channels, idx);
                            break;
                        }
                    }
                }
            }
            if (matchedGroup.isEmpty()) {
                for (LiveCatalog.Group g : session.groups) {
                    if (g == null || LivePreferences.SEARCH_GROUP_NAME.equals(g.name)) continue;
                    int idx = g.channels.indexOf(channel);
                    if (idx >= 0) {
                        matchedGroup = g.name;
                        matchedOrderKey = LivePreferences.channelOrderKeyAt(g.channels, idx);
                        break;
                    }
                }
            }
        }
        if (matchedGroup.isEmpty()) matchedGroup = preferredGroup;
        rememberReturnFocus(srcUrl, matchedGroup, matchedOrderKey, channel);
    }

    static ReturnFocusMatch resolveReturnFocus(
            List<LiveCatalog.Group> displayGroups, ReturnFocusState state) {
        if (displayGroups == null || displayGroups.isEmpty() || state == null) return null;
        if (!state.groupName.isEmpty()) {
            for (int gIdx = 0; gIdx < displayGroups.size(); gIdx++) {
                LiveCatalog.Group g = displayGroups.get(gIdx);
                if (g == null || !state.groupName.equals(g.name)) continue;
                ReturnFocusMatch hit = matchChannelInGroup(gIdx, g, state, true);
                if (hit != null) return hit;
                break;
            }
        }
        for (int gIdx = 0; gIdx < displayGroups.size(); gIdx++) {
            LiveCatalog.Group g = displayGroups.get(gIdx);
            if (g == null || LivePreferences.SEARCH_GROUP_NAME.equals(g.name)) continue;
            if (!state.groupName.isEmpty() && state.groupName.equals(g.name)) continue;
            ReturnFocusMatch hit = matchChannelInGroup(gIdx, g, state, false);
            if (hit != null) return hit;
        }
        return null;
    }

    private static ReturnFocusMatch matchChannelInGroup(
            int gIdx, LiveCatalog.Group group, ReturnFocusState state, boolean allowOrderKey) {
        if (group == null || group.channels == null || group.channels.isEmpty()) return null;
        List<String> keys = LivePreferences.assignGroupChannelKeys(group.channels);
        if (allowOrderKey && !state.channelOrderKey.isEmpty()) {
            for (int i = 0; i < keys.size(); i++) {
                if (state.channelOrderKey.equals(keys.get(i))) {
                    return new ReturnFocusMatch(gIdx, group.name, i, keys.get(i));
                }
            }
        }
        if (!state.firstStreamUrl.isEmpty()) {
            for (int i = 0; i < group.channels.size(); i++) {
                LiveCatalog.Channel ch = group.channels.get(i);
                if (ch == null || ch.streams == null) continue;
                for (LiveCatalog.Stream st : ch.streams) {
                    if (st != null && state.firstStreamUrl.equals(st.url)) {
                        String key = i < keys.size() ? keys.get(i) : "";
                        return new ReturnFocusMatch(gIdx, group.name, i, key);
                    }
                }
            }
        }
        if (!state.channelId.isEmpty() && !state.channelName.isEmpty()) {
            for (int i = 0; i < group.channels.size(); i++) {
                LiveCatalog.Channel ch = group.channels.get(i);
                if (ch != null
                        && state.channelId.equals(ch.id)
                        && state.channelName.equals(ch.name)) {
                    String key = i < keys.size() ? keys.get(i) : "";
                    return new ReturnFocusMatch(gIdx, group.name, i, key);
                }
            }
        }
        if (!state.channelName.isEmpty()) {
            for (int i = 0; i < group.channels.size(); i++) {
                LiveCatalog.Channel ch = group.channels.get(i);
                if (ch != null && state.channelName.equals(ch.name)) {
                    String key = i < keys.size() ? keys.get(i) : "";
                    return new ReturnFocusMatch(gIdx, group.name, i, key);
                }
            }
        }
        return null;
    }

    TvV17LiveScreen(MainActivity activity) {
        a = activity;
    }

    /** 构建直播页，频道目录和首帧等待共用预览区域 */
    void show() {
        a.renderPage("", "");
        context = new TvSearchContext(a.config, a.privateMode, a.engineEpoch);
        sources = LiveController.sourcesFor(a);
        pendingReturnFocus = a.privateMode ? null : lastReturnFocus;
        if (pendingReturnFocus == null && !a.privateMode) {
            String last = a.prefs.getString(Prefs.LIVE_LAST_CHANNEL, "");
            if (!last.isEmpty()) pendingReturnFocus = new ReturnFocusState("", "", "", last, "", "");
        }

        if (a.scroll != null) a.root.removeView(a.scroll);

        LinearLayout shell = a.vertical();
        shell.setTag("v17-live-shell");
        shell.setClipChildren(false);
        shell.setClipToPadding(false);
        a.root.addView(shell, new FrameLayout.LayoutParams(-1, -1));
        HomeDock dock = HomeDock.attach(a, "nav-live", shell);
        a.liveSession = null;
        if (sources.isEmpty()) {
            shell.setPadding(a.dp(48), a.dp(24), a.dp(48), a.dp(20));
            buildEmptyState(shell);
            return;
        }
        if (dock != null) dock.livePage = this;
        stage = new FrameLayout(a);
        stage.setTag("live-stage");
        stage.setBackgroundColor(Color.BLACK);
        stage.setFocusable(true);
        stage.setFocusableInTouchMode(true);
        UiCompat.setDefaultFocusHighlightEnabled(stage, false);
        shell.addView(stage, new LinearLayout.LayoutParams(-1, -1));
        TextView status = a.text("", 14, 0xffcbd5e1);
        status.setGravity(Gravity.CENTER);
        banner = new LiveBanner(a, false);
        preview = new LivePreview(a, status, banner.quality);
        stage.addView(preview, new FrameLayout.LayoutParams(-1, -1));
        stage.addView(status, new FrameLayout.LayoutParams(-1, -1));
        // 预览表面由解码器接管，动画单独放在黑色遮罩上方，不参与选台焦点。
        int size = a.dp(BrandLogoLoaderView.SIZE_DP);
        stage.addView(preview.loading, new FrameLayout.LayoutParams(size, size, Gravity.CENTER));
        stage.setOnClickListener(v -> enterFullscreen());
        stage.addView(banner, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        addChannelButton();
        TextView hint = a.text("按确定键全屏 · 按菜单键选台", 15, Color.WHITE);
        hint.setFocusable(false);
        hint.setClickable(false);
        hint.setBackground(TvV17Surface.rounded(0xc0101521, a.dp(20), 0, 0));
        hint.setPadding(a.dp(18), a.dp(8), a.dp(18), a.dp(8));
        FrameLayout.LayoutParams position = new FrameLayout.LayoutParams(
                -2, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        position.topMargin = a.dp(16);
        stage.addView(hint, position);
        hint.postDelayed(() -> stage.removeView(hint), 3000);
        String lastUrl = a.prefs != null ? a.prefs.getString(Prefs.LIVE_LAST_SOURCE_URL, "") : "";
        activeSourceIdx = LivePreferences.resolveInitialSourceIndex(sources, lastUrl);
        loadActiveSource(false);
    }

    private void buildEmptyState(LinearLayout shell) {
        FrameLayout centerHost = new FrameLayout(a);
        LinearLayout card = a.vertical();
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setPadding(a.dp(40), a.dp(36), a.dp(40), a.dp(34));
        card.setBackground(TvPageSurface.panel(a));
        UiCompat.setElevation(card, a.dp(12));

        BroadcastGlyph emblem = new BroadcastGlyph(a, 0xff7cb8ff);
        card.addView(emblem, new LinearLayout.LayoutParams(a.dp(56), a.dp(56)));
        a.gap(card, 16);

        TextView heading = a.text("尚未添加电视直播源", 22, TvV17Theme.TEXT);
        heading.setTypeface(null, Typeface.BOLD);
        card.addView(heading);
        a.gap(card, 8);

        // 隐私空间和未配置官方服务的安装仍只提供本地导入。
        boolean official = !a.privateMode && CmsLibraryScreen.enabled(a);
        TextView sub =
                a.text(
                        official
                                ? "刷新以获取最新的电视直播源，也可以自行导入 M3U、TXT（#genre#）或 JSON 频道列表。"
                                : "支持导入多份 M3U、TXT (#genre#) 与 JSON 直播源，自动聚合同名频道、支持 IPv6 优选、udpxy 组播转单播与 XMLTV 实时节目单。",
                        14,
                        TvV17Theme.MUTED);
        sub.setGravity(Gravity.CENTER);
        sub.setLineSpacing(a.dp(4), 1f);
        card.addView(sub);
        a.gap(card, 22);

        // 两个动作并排，保留原导入按钮的遥控器标识。
        LinearLayout actions = a.row();
        Button importBtn =
                a.navButton(
                        "＋ 导入电视直播源",
                        "v17-live-empty-import",
                        () -> SourceController.showLiveImportDialog(a));
        importBtn.setPadding(a.dp(28), a.dp(12), a.dp(28), a.dp(12));
        if (official) {
            Button refreshBtn = a.navButton("刷新直播源", "v17-live-refresh", this::refreshSources);
            refreshBtn.setPadding(a.dp(28), a.dp(12), a.dp(28), a.dp(12));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.rightMargin = a.dp(12);
            actions.addView(refreshBtn, lp);
        }
        actions.addView(importBtn, new LinearLayout.LayoutParams(-2, -2));
        card.addView(actions, new LinearLayout.LayoutParams(-2, -2));

        centerHost.addView(card, new FrameLayout.LayoutParams(a.dp(560), -2, Gravity.CENTER));
        shell.addView(centerHost, new LinearLayout.LayoutParams(-1, 0, 1f));
        a.ui.post(actions.getChildAt(0)::requestFocus);
    }

    /** 刷新时先更新官方目录，再沿用已有的频道聚合和加载流程 */
    void refreshSources() {
        if (a.privateMode || !CmsLibraryScreen.enabled(a)) {
            loadActiveSource(true);
            return;
        }
        // 成功后由官方配置回调重绘当前页，避免对同一份远程目录请求两次。
        int ticket = a.generation;
        // 有频道时沿用预览等待层，空列表则在原按钮内反馈，保留遥控器焦点。
        Button refresh = preview == null ? a.root.findViewWithTag("v17-live-refresh") : null;
        if (refresh != null) BrandLogoLoaderView.setInline(refresh, true);
        if (preview != null) preview.loading.setVisibility(View.VISIBLE);
        a.reloadOfficialContent(() -> {
            if (ticket != a.generation || a.isFinishing() || a.isDestroyed()) return;
            if (refresh != null) BrandLogoLoaderView.setInline(refresh, false);
            a.toast("未能更新官方直播源，已保留原有配置");
            loadActiveSource(true);
        });
    }

    static final class LiveBanner extends LinearLayout {
        final TextView quality;
        private final TextView inspectorTitle;
        private final TextView program;
        private final TextView stationMark;
        private final ImageView stationLogo;
        private final Runnable fade = () -> animate().alpha(0f).setDuration(220).start();

        LiveBanner(MainActivity a, boolean fullscreen) {
            super(a);
            setOrientation(VERTICAL);
            setAlpha(0f);
            quality = a.text("", 12, 0xffe8eef7);
            setPadding(a.dp(40), a.dp(64), a.dp(40), a.dp(22));
            setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[]{0x00000000, 0xf0080b12}));
            LinearLayout row = a.row();
            row.setGravity(Gravity.CENTER_VERTICAL);
            FrameLayout logo = new FrameLayout(a);
            logo.setBackground(TvV17Surface.rounded(0x35ffffff, a.dp(10), 0x38ffffff, a.dp(1)));
            stationMark = a.text("", 14, Color.WHITE);
            stationMark.setGravity(Gravity.CENTER);
            logo.addView(stationMark);
            stationLogo = new ImageView(a);
            stationLogo.setScaleType(ImageView.ScaleType.FIT_CENTER);
            logo.addView(stationLogo);
            row.addView(logo, new LinearLayout.LayoutParams(a.dp(46), a.dp(46)));
            LinearLayout details = a.vertical();
            details.setPadding(a.dp(14), 0, a.dp(12), 0);
            LinearLayout headline = a.row();
            headline.setGravity(Gravity.CENTER_VERTICAL);
            inspectorTitle = a.text("", 21, Color.WHITE);
            inspectorTitle.setSingleLine(true);
            inspectorTitle.setMaxWidth(a.dp(300));
            inspectorTitle.setEllipsize(TextUtils.TruncateAt.END);
            inspectorTitle.setTypeface(null, Typeface.BOLD);
            headline.addView(inspectorTitle);
            TextView badge = a.text("直播", 10, Color.WHITE);
            badge.setBackground(TvV17Surface.rounded(0xffdf394b, a.dp(4), 0, 0));
            badge.setPadding(a.dp(6), a.dp(2), a.dp(6), a.dp(2));
            LinearLayout.LayoutParams tag = new LinearLayout.LayoutParams(-2, -2);
            tag.leftMargin = a.dp(10);
            headline.addView(badge, tag);
            headline.addView(quality);
            details.addView(headline);
            program = a.text("", 13, 0xffdae3ee);
            program.setSingleLine(true);
            program.setEllipsize(TextUtils.TruncateAt.END);
            details.addView(program);
            row.addView(details, new LinearLayout.LayoutParams(0, -2, 1f));
            if (fullscreen) row.addView(a.text("上下换台   ·   确认选台", 13, 0xffe3e9f2));
            addView(row);
        }

        void reveal() {
            removeCallbacks(fade);
            animate().cancel();
            setAlpha(1f);
            postDelayed(fade, 3800);
        }

        void bind(MainActivity a, LiveCatalog.Channel channel) {
            inspectorTitle.setText(channel.name);
            stationMark.setText(LivePreferences.channelMonogram(channel.name));
            TvLiveChannelDrawer.bindChannelLogo(a, stationLogo, stationMark, channel.logo);
            if (!a.privateMode) a.prefs.edit().putString(Prefs.LIVE_LAST_CHANNEL, channel.name).apply();
            String now = channel.options.get("epg");
            String next = channel.options.get("epg-next");
            if (a.liveSession != null && a.liveSession.epgGuide != null) {
                long time = System.currentTimeMillis();
                LiveEpgService.Program current = a.liveSession.epgGuide.currentProgram(
                        channel.id, channel.options.get("tvg-name"), channel.name, time);
                if (current != null) now = current.timeRangeLabel() + " " + current.title;
                List<LiveEpgService.Program> upcoming = a.liveSession.epgGuide.upcomingPrograms(
                        channel.id, channel.options.get("tvg-name"), channel.name, time, 1);
                if (!upcoming.isEmpty()) next = upcoming.get(0).title;
            }
            program.setText((TextUtils.isEmpty(now) ? "" : now)
                    + (TextUtils.isEmpty(next) ? "" : "   接下来  " + next));
            program.setVisibility(program.length() == 0 ? View.GONE : View.VISIBLE);
        }
    }

    private void addChannelButton() {
        TextView more = a.text("☰  选台", 13, Color.WHITE);
        more.setBackground(TvV17Surface.rounded(0x8c101521, a.dp(18), 0x30ffffff, a.dp(1)));
        more.setPadding(a.dp(14), a.dp(8), a.dp(14), a.dp(8));
        more.setOnClickListener(v -> showChannelDrawer());
        more.setFocusable(false);
        FrameLayout.LayoutParams button = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.RIGHT);
        button.setMargins(0, a.dp(16), a.dp(30), 0);
        stage.addView(more, button);
    }

    private void showChannelDrawer() {
        if (a.liveSession == null) {
            showSources(a);
            return;
        }
        banner.setAlpha(0f);
        TvLiveChannelDrawer.show(a, this);
    }

    private void enterFullscreen() {
        if (inspectedChannel == null) {
            showChannelDrawer();
            return;
        }
        LiveController.playFromCatalog(a, a.liveSession.source, a.liveSession.catalog,
                inspectedChannel, preview.activeStream(inspectedChannel), context);
    }

    boolean pageKey(KeyEvent event, boolean onDock) {
        int key = event.getKeyCode();
        boolean up = event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled();
        if (key == KeyEvent.KEYCODE_MENU) {
            if (up) {
                if (onDock) a.homeDock.returnToContent();
                showChannelDrawer();
            }
            return true;
        }
        if (onDock && (key == KeyEvent.KEYCODE_ENTER || key == KeyEvent.KEYCODE_DPAD_CENTER)) {
            if (up) enterFullscreen();
            return true;
        }
        if (onDock || inspectedChannel == null) return false;
        // 导航栏按下方向键时焦点已移入画面，随后到达的重复事件和抬键不能换台或切线。
        boolean firstDown = event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0;
        if (key == KeyEvent.KEYCODE_DPAD_UP && a.homeDock.topMode) {
            if (firstDown) a.homeDock.focusFromMenuKey();
            return true;
        }
        if (key == KeyEvent.KEYCODE_DPAD_LEFT || key == KeyEvent.KEYCODE_DPAD_RIGHT) {
            if (firstDown) {
                preview.changeLine(key == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 1);
                banner.reveal();
            }
            return true;
        }
        if (key == KeyEvent.KEYCODE_DPAD_DOWN || key == KeyEvent.KEYCODE_CHANNEL_DOWN
                || key == KeyEvent.KEYCODE_CHANNEL_UP) {
            if (firstDown) {
                LiveSession session = a.liveSession;
                int index = session.step(key == KeyEvent.KEYCODE_CHANNEL_UP ? -1 : 1);
                if (index >= 0) selectChannel(session.channels.get(index));
            }
            return true;
        }
        return false;
    }

    void selectChannel(LiveCatalog.Channel channel) {
        LiveSession session = a.liveSession;
        session.index = session.channels.indexOf(channel);
        inspectedChannel = channel;
        rememberLiveChannel(session.source, session, channel);
        preview.select(channel);
        banner.bind(a, channel);
        banner.reveal();
    }

    void chooseLine() {
        LiveCatalog.Channel channel = inspectedChannel;
        new AppDialog.Builder(a)
                .setTitle(channel.name + " · 选择线路")
                .setItems(LiveController.streamLabelsFor(a, channel), (dialog, index) -> {
                    preview.changeLine(index - channel.streams.indexOf(preview.activeStream(channel)));
                    banner.reveal();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    static void showSources(MainActivity a) {
        List<LiveCatalog.Source> available = LiveController.sourcesFor(a);
        List<String> labels = new ArrayList<>();
        labels.add("刷新直播源");
        labels.add("导入直播源");
        for (LiveCatalog.Source source : available) labels.add(source.owner + " · " + source.name);
        new AppDialog.Builder(a)
                .setTitle("直播源管理")
                .setItems(labels.toArray(new String[0]), (dialog, index) -> {
                    if (index >= 2) {
                        a.prefs.edit().putString(Prefs.LIVE_LAST_SOURCE_URL,
                                available.get(index - 2).selectionKey()).apply();
                    }
                    if (a.isLive()) a.leavePlayback();
                    if (index == 1) {
                        SourceController.showLiveImportDialog(a);
                    } else if (index >= 2) {
                        a.liveSources();
                    } else if (a.homeDock != null && a.homeDock.livePage != null) {
                        a.homeDock.livePage.refreshSources();
                    } else {
                        a.reloadOfficialContent();
                    }
                })
                .setNegativeButton("返回", null)
                .show();
    }

    /** 直播目录未命中缓存时提示等待，失败后保留已在播放的频道 */
    private void loadActiveSource(boolean forceRefresh) {
        if (sources.isEmpty()) return;
        LiveCatalog.Source source = sources.get(activeSourceIdx);
        a.prefs.edit().putString(Prefs.LIVE_LAST_SOURCE_URL, source.selectionKey()).apply();
        int serial = ++loadSerial;
        LiveCatalog.Catalog cached = forceRefresh ? null : LiveController.peekCachedCatalog(a, source);
        if (cached != null) {
            openCatalog(source, cached);
            return;
        }
        preview.loading.setVisibility(View.VISIBLE);
        int ticket = a.generation;
        a.submitPage(() -> {
            try {
                LiveCatalog.Catalog catalog = LiveController.loadCatalog(a, source, forceRefresh);
                a.ui.post(() -> {
                    if (serial != loadSerial || ticket != a.generation || a.isFinishing()
                            || !context.matches(a.config, a.privateMode, a.engineEpoch)) return;
                    openCatalog(source, catalog);
                    if (forceRefresh) a.toast("已刷新 " + catalog.channelCount() + " 个直播频道");
                });
            } catch (Exception error) {
                a.ui.post(() -> {
                    if (serial != loadSerial || ticket != a.generation || a.isFinishing()) return;
                    CrashReportUploader.onPlaybackFailure(a, 0, "读取直播源失败",
                            "phase=live-catalog, source=" + source.name + ", error=" + error.getClass().getSimpleName());
                    preview.loading.setVisibility(View.GONE);
                    if (inspectedChannel == null) preview.status.setText("读取直播源失败，按确认键刷新或切换直播源");
                    a.toast("读取直播源失败：" + a.message(error));
                });
            }
        });
    }

    /** 目录加载完成后交给选台流程，空频道不再保留等待层 */
    private void openCatalog(LiveCatalog.Source source, LiveCatalog.Catalog catalog) {
        LiveSession session = LivePreferences.openSession(a, source, catalog);
        a.liveSession = session;
        session.epgGuide = LiveController.peekCachedGuide(a, source);
        if (session.channels.isEmpty()) {
            inspectedChannel = null;
            preview.select(null);
            preview.loading.setVisibility(View.GONE);
            preview.status.setText("暂无可播放频道，按确认键管理分组或直播源");
            return;
        }
        ReturnFocusState state = pendingReturnFocus;
        pendingReturnFocus = null;
        if (state == null && inspectedChannel != null) state = lastReturnFocus;
        ReturnFocusMatch match = state != null && (state.sourceUrl.isEmpty()
                || state.sourceUrl.equals(source.url)) ? resolveReturnFocus(session.groups, state) : null;
        selectChannel(match == null ? session.channels.get(0)
                : session.groups.get(match.groupIndex).channels.get(match.channelIndex));
    }

    /** The preview owns its decoder only while the live tab is visible. */
    private static final class LivePreview extends android.view.TextureView
            implements android.view.TextureView.SurfaceTextureListener {
        private final MainActivity host;
        private final TextView status;
        private final BrandLogoLoaderView loading;
        private final TextView quality;
        private LiveCatalog.Channel channel;
        private int line;
        private MoviePlayer player;
        private android.view.Surface surface;
        private final Runnable tune = this::startLine;
        private final Runnable timeout = () -> failLine(0, "首帧超时 15s");

        /** 频道目录、连接和首帧等待复用同一动画 */
        LivePreview(MainActivity host, TextView status, TextView quality) {
            super(host);
            this.host = host;
            this.status = status;
            loading = new BrandLogoLoaderView(host);
            loading.setContentDescription("正在连接直播");
            this.quality = quality;
            setSurfaceTextureListener(this);
        }

        /** 切台从选中开始等待，刷新后仍为当前频道则复用现有画面 */
        void select(LiveCatalog.Channel selected) {
            if (channel == selected) {
                // 目录刷新命中原频道时也可能已经用完可试的线路。
                boolean pending = channel != null && line < channel.streams.size() && status.getBackground() != null;
                loading.setVisibility(pending ? View.VISIBLE : View.GONE);
                return;
            }
            boolean switching = channel != null;
            stop();
            channel = selected;
            line = 0;
            loading.setVisibility(channel == null ? View.GONE : View.VISIBLE);
            status.setText(channel == null ? "暂无频道" : "");
            if (channel != null && surface != null) postDelayed(tune, switching ? 280 : 0);
        }

        LiveCatalog.Stream activeStream(LiveCatalog.Channel selected) {
            return selected.streams.get(selected == channel && line < selected.streams.size() ? line : 0);
        }

        void changeLine(int direction) {
            int count = channel.streams.size();
            if (count < 2) {
                host.toast("当前频道只有一条线路");
                return;
            }
            stop();
            line = (line + count + direction) % count;
            post(tune);
        }

        /** 线路重试期间保留动画，只有线路耗尽后才显示失败提示 */
        private void startLine() {
            if (channel == null || surface == null || getWindowVisibility() != VISIBLE
                    || !isShown() || player != null) return;
            if (line >= channel.streams.size()) {
                loading.setVisibility(View.GONE);
                status.setText("暂时无法预览，按确认键全屏重试");
                return;
            }
            quality.setText("   线路 " + (line + 1));
            LiveCatalog.Stream stream = channel.streams.get(line);
            String url = LiveQualityPolicy.rewriteMulticastUrl(stream.url,
                    host.prefs.getString(Prefs.LIVE_UDPXY_URL, ""));
            if (LiveQualityPolicy.isMulticastUrl(url) || !LiveController.isDirectExoLiveUrl(url)) {
                failLine(0, "预览不支持此线路");
                return;
            }
            status.setText("");
            loading.setVisibility(View.VISIBLE);
            try {
                player = new MoviePlayer(host);
                org.json.JSONObject options = new org.json.JSONObject();
                options.put("live", true);
                options.put("livePreferHighQuality", host.prefs.getBoolean(Prefs.LIVE_HIGH_QUALITY, true));
                player.setOptions(options);
                player.configureDefaultAudio();
                player.setSurface(surface);
                player.setDataSource(host, android.net.Uri.parse(
                        LiveQualityPolicy.isEmbyLiveUrl(url) ? url : LocalProxy.rewrite(url)), stream.headers);
                player.setOnPreparedListener(p -> { if (player == p) p.start(); });
                player.setOnVideoSizeChangedListener((p, w, h) -> {
                    if (player != p || w <= 0 || h <= 0) return;
                    quality.setText("   " + h + "P   ·   线路 " + (line + 1));
                    float scale = Math.min((float) getWidth() / w, (float) getHeight() / h);
                    android.graphics.Matrix fit = new android.graphics.Matrix();
                    fit.setScale(scale * w / getWidth(), scale * h / getHeight(),
                            getWidth() / 2f, getHeight() / 2f);
                    setTransform(fit);
                });
                player.setOnErrorListener((p, what, extra) -> {
                    post(() -> {
                        if (player == p) failLine(what, p.getFailureMessage(what));
                    });
                    return true;
                });
                player.setOnCompletionListener(p -> post(() -> {
                    if (player == p) failLine(0, "直播流结束");
                }));
                postDelayed(timeout, 15000);
                player.prepareAsync();
            } catch (Exception failure) {
                failLine(0, "初始化失败 " + failure.getClass().getSimpleName());
            }
        }

        private void failLine(int code, String reason) {
            if (!host.privateMode) {
                CrashReportUploader.onPlaybackFailure(host, code, "直播预览 · " + channel.name
                                + " · 线路 " + (line + 1) + " · " + reason,
                        "phase=live-preview, channel=" + channel.name
                                + ", source=" + (host.liveSession == null ? "" : host.liveSession.source.name)
                                + ", line=" + (line + 1) + "/" + channel.streams.size()
                                + (player == null ? "" : "\n" + player.decoderDiagnostics()));
            }
            stop();
            line++;
            post(tune);
        }

        private void stop() {
            removeCallbacks(tune);
            removeCallbacks(timeout);
            MoviePlayer old = player;
            player = null;
            if (old != null) old.release();
            setKeepScreenOn(false);
            status.setBackgroundColor(Color.BLACK);
        }

        @Override protected void onWindowVisibilityChanged(int visibility) {
            super.onWindowVisibilityChanged(visibility);
            if (surface == null) return;
            if (visibility == VISIBLE) post(tune);
            else stop();
        }

        @Override public void onSurfaceTextureAvailable(android.graphics.SurfaceTexture texture, int w, int h) {
            surface = new android.view.Surface(texture);
            status.setBackgroundColor(Color.BLACK);
            startLine();
        }

        /** 真实画面到达时同时收起连接动画与黑色遮罩 */
        @Override public void onSurfaceTextureUpdated(android.graphics.SurfaceTexture texture) {
            if (player != null && status.getBackground() != null) {
                removeCallbacks(timeout);
                loading.setVisibility(View.GONE);
                status.setBackground(null);
                status.setText("");
                setKeepScreenOn(true);
            }
        }

        @Override public boolean onSurfaceTextureDestroyed(android.graphics.SurfaceTexture texture) {
            stop();
            surface.release();
            surface = null;
            return true;
        }

        @Override public void onSurfaceTextureSizeChanged(android.graphics.SurfaceTexture texture, int w, int h) {}
    }

    private static final class BroadcastGlyph extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF arc = new RectF();

        BroadcastGlyph(Context ctx, int color) {
            super(ctx);
            paint.setColor(color);
            paint.setStrokeCap(Paint.Cap.ROUND);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) return;
            float cx = w * 0.5f;
            float cy = h * 0.54f;
            float r = Math.min(w, h) * 0.42f;

            paint.setStyle(Paint.Style.FILL);
            canvas.drawCircle(cx, cy, r * 0.16f, paint);

            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(Math.max(2.5f, r * 0.11f));
            for (float scale : new float[] {0.48f, 0.82f}) {
                float rad = r * scale;
                arc.set(cx - rad, cy - rad, cx + rad, cy + rad);
                canvas.drawArc(arc, -42f, 84f, false, paint);
                canvas.drawArc(arc, 138f, 84f, false, paint);
            }
            canvas.drawLine(cx, cy + r * 0.22f, cx, cy + r * 0.85f, paint);
            canvas.drawLine(cx - r * 0.36f, cy + r * 0.85f, cx + r * 0.36f, cy + r * 0.85f, paint);
        }
    }
}
