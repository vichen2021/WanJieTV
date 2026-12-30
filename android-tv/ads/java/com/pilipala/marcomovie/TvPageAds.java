package com.pilipala.marcomovie;

import android.os.SystemClock;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import com.apex.adx.*;
import com.apex.adx.domain.ApexAdxError;
import com.apex.adx.listener.*;
import com.apex.adx.req.*;
import com.pilipala.wjcms.*;
import java.io.IOException;
import org.json.JSONException;

/** 启动广告串行展示，横幅跟随当前页面。 */
public final class TvPageAds implements MainActivity.PageAds {
    private MainActivity activity;
    private CmsAccountSession session;
    private android.content.SharedPreferences startupSlot;
    private Request active;
    private boolean onHome, homeRequested, startupReady;

    /** 按网关隔离上次的公开广告位标识，启动即预加载，展示必须等本次在线授权 */
    public void start(MainActivity host) {
        activity = host;
        session = CmsAccountScreen.session(host);
        if (session == null || host.privateMode) return;
        active = new Request(TvAdSlot.Format.Splash);
        active.stage = "Config";
        active.traceSplash("request");
        startupSlot = host.getSharedPreferences("tv_splash_" + CmsNoticeConfig.origin(host).hashCode(), 0);
        String appId = startupSlot.getString("app", "");
        if (!appId.isEmpty()) {
            active.slot = new TvAdSlot(TvAdSlot.Format.Splash, appId,
                    startupSlot.getString("placement", ""), startupSlot.getString("slot", ""));
            active.traceSplash("prewarm");
            active.initialize();
        }
    }

    /** 仅在开屏请求仍有效时保留启动动画 */
    public boolean waitingForSplash() {
        return active != null && active.format == TvAdSlot.Format.Splash;
    }

    /** 本次在线配置决定能否展示，离开启动页后只更新下次预加载用的标识 */
    public void configReady() {
        activity.runOnUiThread(() -> {
            if (startupSlot == null || activity.isFinishing() || activity.isDestroyed()) return;
            TvAdSlot current = null;
            try {
                current = TvAdSlot.select(session.cachedPageAds(), TvAdSlot.Format.Splash.ordinal());
            } catch (JSONException invalid) {
                AppLog.w("TvPageAds", "invalid splash config");
            }
            // 禁用和免广告均移除预加载标识，不缓存任何权益判定。
            if (current == null) startupSlot.edit().clear().apply();
            else startupSlot.edit().putString("app", current.appId).putString("placement", current.placementId)
                    .putString("slot", current.slotId).apply();
            startupReady = true;
            if (!waitingForSplash()) {
                if (onHome) home();
                return;
            }
            active.traceSplash(current == null ? "no splash slot" : "config ready");
            // 平台或广告位已变更时丢弃旧素材，禁止用旧标识产生展示。
            if (current == null || (active.slot != null && !active.matches(current))) {
                active.close();
                return;
            }
            boolean cold = active.slot == null;
            if (cold) active.slot = current;
            active.slot.startTracking(session, "Startup");
            if (cold) active.initialize();
            else active.showSplashIfReady();
        });
    }

    private boolean firstFrameDrawn;

    /** 首帧后最多等待五秒，配置与素材共用时限，首页出现后不补弹 */
    public void firstFrame() {
        firstFrameDrawn = true;
        if (!waitingForSplash()) return;
        active.traceSplash("first frame");
        activity.ui.postDelayed(active.timeout, 5000);
        active.showSplashIfReady();
    }

    /** 首页仅在配置就绪且本次启动未展示开屏时请求一次插屏 */
    public void home() {
        onHome = true;
        if (startupReady && !homeRequested && active == null) {
            homeRequested = true;
            active = new Request(TvAdSlot.Format.Interstitial);
            active.load();
        }
    }

    /** 初次挂载首页前保留开屏请求，离开首页后取消迟到的展示 */
    public void leave() {
        // 官方片源返回后原地刷新首页也会重新挂载根视图，不应打断正在加载的广告。
        if (onHome && activity.current != null && activity.current.home) return;
        if (onHome) homeRequested = true;
        onHome = false;
        if (active != null && (homeRequested || active.format != TvAdSlot.Format.Splash)) active.close();
    }

    /** 横幅按页面独立获取配置，不依赖启动广告的展示结果 */
    public void banner(android.widget.LinearLayout panel, String scene) {
        if (session == null) return;
        if (active != null) active.close();
        active = new Request(TvAdSlot.Format.Banner);
        active.panel = panel;
        active.scene = scene;
        active.load();
    }

    public void destroy() {
        onHome = false;
        if (active != null) active.close();
    }

    private final class Request {
        final TvAdSlot.Format format;
        String scene;
        boolean displayed;
        final FrameLayout container = new FrameLayout(activity);
        final Runnable timeout = () -> fail("Timeout", null);
        ApexAdxSplash splash;
        ApexAdxInterstitial interstitial;
        android.widget.LinearLayout panel;
        TvInterstitialHost host;
        ApexAdxBanner banner;
        TvAdSlot slot;
        String stage = "Init";

        Request(TvAdSlot.Format format) { this.format = format; }

        final long requestedAt = SystemClock.elapsedRealtime();

        void traceSplash(String event) {
            if (format != TvAdSlot.Format.Splash) return;
            String line = "Splash +" + (SystemClock.elapsedRealtime() - requestedAt) + "ms " + event;
            AppLog.i("TvPageAds", line);
            if ((activity.getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
                android.content.SharedPreferences log = activity.getSharedPreferences("splash_trace", 0);
                String previous = event.equals("request") ? "" : log.getString("events", "");
                log.edit().putString("events", previous + line + "\n").apply();
            }
        }

        /** 插屏和横幅优先复用账号队列中仍有效的页面广告配置 */
        void load() {
            stage = "Config";
            CmsAccountSession.enqueue(() -> {
                try {
                    TvAdSlot selected = TvAdSlot.fetch(session, format.ordinal(), false);
                    activity.runOnUiThread(() -> {
                        // 离开页面后丢弃迟到的结果，避免在其他页面弹出插屏。
                        if (active != this) return;
                        slot = selected;
                        if (slot == null) { close(); return; }
                        activity.ui.postDelayed(timeout, 15000);
                        initialize();
                    });
                } catch (IOException | JSONException e) {
                    AppLog.w("TvPageAds", format + " config unavailable");
                    activity.runOnUiThread(this::close);
                }
            });
        }

        /** 开屏允许提前初始化，其他广告仍在获得在线广告位后初始化 */
        void initialize() {
            stage = "Init";
            // 预加载阶段不按旧广告位上报，本次在线确认后再关联账号。
            if (format != TvAdSlot.Format.Splash) {
                slot.startTracking(session, format == TvAdSlot.Format.Interstitial ? "Home" : scene);
            }
            traceSplash("init start");
            ApexAdx sdk = ApexAdx.getInstance();
            sdk.initialize(activity.getApplication(), slot.appId, new ApexAdxInitListener() {
                public void onInitSuccess() {
                    if (active != Request.this) return;
                    sdk.setPersonalizedAdvertisingEnabled(false);
                    traceSplash("init complete");
                    stage = "Load";
                    if (format == TvAdSlot.Format.Splash) splash();
                    else if (format == TvAdSlot.Format.Interstitial) interstitial();
                    else banner();
                }
                public void onInitFailed(int code, String msg) { fail("Sdk", String.valueOf(code)); }
            });
        }

        /** 仅 SDK 确认曝光才记录展示，加载成功不代表展示成功。 */
        void shown() {
            if (active != this) return;
            slot.event("Show");
            // 保留 SDK 原始回调记录；只核验首次展示，横幅还需等待布局确认。
            if (!displayed && format != TvAdSlot.Format.Banner) slot.confirmVisible(activity);
            displayed = true;
            activity.ui.removeCallbacks(timeout);
            AppLog.i("TvPageAds", format + " shown");
        }

        void error(ApexAdxError e) {
            fail(e.msg != null && e.msg.contains("无广告返回") ? "NoFill" : "Sdk", e.code);
        }

        void fail(String reason, String code) {
            if (active != this) return;
            traceSplash(stage + " " + reason + " " + code);
            AppLog.w("TvPageAds", format + " " + stage + " " + reason + " " + code);
            if (slot != null) slot.report(stage, reason, code);
            release();
        }

        void close() {
            if (active != this) return;
            if (slot != null) slot.event(displayed ? "Close" : "Cancel");
            release();
        }

        /** 开屏退出后放行首页，首页自身判断是否需要插屏兜底 */
        void release() {
            traceSplash("closed at " + stage);
            active = null;
            activity.ui.removeCallbacks(timeout);
            if (container.getParent() != null) ((ViewGroup) container.getParent()).removeView(container);
            if (splash != null) splash.destroy();
            if (interstitial != null) {
                TvInterstitialHost.pending = null;
                if (host != null) host.dismissAd();
                interstitial.destroy();
            }
            if (banner != null) banner.destroyAd();
            if (format == TvAdSlot.Format.Splash) activity.openStartupHomeIfResumed();
        }

        /** 预加载和本次在线配置必须属于同一平台和同一广告位 */
        boolean matches(TvAdSlot current) {
            return current != null && slot.slotId.equals(current.slotId) && slot.appId.equals(current.appId)
                    && slot.placementId.equals(current.placementId);
        }

        /** 首帧、素材和在线权益均就绪后只展示一次，账号变化使配置失效 */
        void showSplashIfReady() {
            if (!firstFrameDrawn || !startupReady || !"Loaded".equals(stage)) return;
            try {
                if (!activity.foreground || !matches(TvAdSlot.select(session.cachedPageAds(), format.ordinal()))) {
                    close();
                    return;
                }
            } catch (JSONException invalid) { close(); return; }
            slot.event("Load");
            stage = "Show";
            activity.addContentView(container, new FrameLayout.LayoutParams(-1, -1));
            splash.showAd(container);
        }

        /** 只预加载开屏，实际展示由在线开关和首帧共同决定 */
        void splash() {
            traceSplash("preload start");
            splash = new ApexAdxSplash(activity, new ApexAdxSplashRequest(slot.placementId, null, null), new ApexAdxSplashListener() {
                /** 过期回调不能再改变当前首页广告状态 */
                public void onSplashAdSuccessPresent() {
                    if (active != Request.this) return;
                    homeRequested = true;
                    traceSplash("presented, skip home interstitial");
                    shown();
                }
                /** 素材先返回时保持在启动页等待在线配置 */
                public void onSplashAdSuccessLoad(String pid) {
                    if (active != Request.this) return;
                    stage = "Loaded";
                    traceSplash("loaded");
                    showSplashIfReady();
                }
                public void onSplashAdClicked() { if (active == Request.this) slot.event("Click"); }
                public void onSplashClosed() { close(); }
                public void onSplashAdFailToLoad(ApexAdxError e, String pid) { error(e); }
                public void onSplashAdShowError(ApexAdxError e, String pid) { error(e); }
            });
            splash.loadAdOnly();
        }

        void interstitial() {
            interstitial = new ApexAdxInterstitial(activity, new ApexAdxInterstitialRequest(slot.placementId, null, null), new ApexAdxInterstitialListener() {
                public void onInterstitialAdLoadSuccess(String pid) {
                    if (active != Request.this) {
                        AppLog.i("TvInterstitial", "home loaded, skipped: page closed");
                        return;
                    }
                    slot.event("Load");
                    stage = "Show";
                    AppLog.i("TvInterstitial", "home loaded, calling show");
                    TvInterstitialHost.pending = screen -> {
                        host = screen;
                        screen.onClose = Request.this::close;
                        interstitial.show(screen, null);
                    };
                    activity.startActivity(new android.content.Intent(activity, TvInterstitialHost.class));

                }
                public void onInterstitialAdPlayStart() { shown(); if (host != null) host.showClose(); }
                public void onInterstitialAdPlayEnd() { if (active == Request.this) slot.event("PlayEnd"); }
                public void onInterstitialAdClicked() { if (active == Request.this) slot.event("Click"); }
                public void onInterstitialAdClosed() { close(); }
                public void onInterstitialAdLoadError(ApexAdxError e, String pid) { error(e); }
                public void onInterstitialAdPlayError(ApexAdxError e, String pid) { stage = "Play"; error(e); }
            });
            AppLog.i("TvInterstitial", "home load requested");
            interstitial.loadInterstitialAd();
        }

        void banner() {
            banner = new ApexAdxBanner(activity, new ApexAdxBannerListener() {
                public void onAdLoadSuccess(String pid) {
                    if (active != Request.this) return;
                    slot.event("Load");
                    stage = "Show";
                    int height = activity.dp(90);
                    if (panel != null) panel.addView(container, -1, height);
                    else activity.root.addView(container, new FrameLayout.LayoutParams(-1, height, Gravity.BOTTOM));
                    banner.showBannerAd(container, new FrameLayout.LayoutParams(-1, height));
                }
                public void onAdShown() {
                    boolean first = !displayed;
                    shown();
                    // SDK 高度为零也可能回调；原始事件照常归档，仅有效可见面积参与分摊。
                    container.post(() -> {
                        if (active != Request.this || container.getChildCount() == 0) return;
                        android.view.View creative = container.getChildAt(0);
                        int w = creative.getWidth(), h = creative.getHeight();
                        if (w == 0 || h == 0) return;
                        if (first && creative.isShown() && creative.getGlobalVisibleRect(new android.graphics.Rect()))
                            slot.confirmVisible(activity);
                        if (panel == null) return;
                        float scale = Math.min((float) container.getWidth() / w, (float) container.getHeight() / h);
                        creative.setPivotX(0);
                        creative.setPivotY(0);
                        creative.setScaleX(scale);
                        creative.setScaleY(scale);
                        creative.setX((container.getWidth() - w * scale) / 2);
                        creative.setY(container.getHeight() - h * scale);
                    });
                }
                public void onAdClicked() { if (active == Request.this) slot.event("Click"); }
                public void onAdClosed() { close(); }
                public void onAdLoadError(ApexAdxError e, String pid) { error(e); }
                public void onAdAutoRefreshed() { if (active == Request.this) slot.event("Refresh"); }
                public void onAdAutoRefreshFail(ApexAdxError e, String pid) { stage = "Refresh"; error(e); }
            });
            banner.loadBannerAd(new ApexAdxBannerRequest(slot.placementId, null, null));
        }
    }
}
