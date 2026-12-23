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
import org.json.JSONObject;

/** 启动广告串行展示，横幅跟随当前页面。 */
public final class TvPageAds implements MainActivity.PageAds {
    private MainActivity activity;
    private CmsAccountClient client;
    private CmsAccountSession session;
    private Request active;
    private boolean onHome, homeRequested;

    public void start(MainActivity host) {
        activity = host;
        String origin = CmsNoticeConfig.origin(host);
        if (origin.isEmpty()) return;
        session = CmsAccountScreen.session(host);
        if (session == null) return;
        client = new CmsAccountClient(origin, null, null);
        request(TvAdSlot.Format.Splash);
    }

    private boolean firstFrameDrawn;

    public void firstFrame() {
        firstFrameDrawn = true;
        if (active == null || active.format != TvAdSlot.Format.Splash) return;
        active.traceSplash("first frame");
        if (active.slot != null) active.initialize();
    }

    public void home() {
        onHome = true;
        if (!homeRequested && active == null && client != null) {
            homeRequested = true;
            request(TvAdSlot.Format.Interstitial);
        }
    }

    public void leave() {
        onHome = false;
        if (active != null && active.format != TvAdSlot.Format.Splash) active.close();
    }

    public void banner(android.widget.LinearLayout panel, String scene) {
        if (client == null) return;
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

    private void request(TvAdSlot.Format format) {
        active = new Request(format);
        active.load();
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

        void load() {
            stage = "Config";
            traceSplash("request");
            if (format == TvAdSlot.Format.Splash) activity.ui.postDelayed(timeout, 5000);
            CmsAccountSession.enqueue(() -> {
                try {
                    if (format == TvAdSlot.Format.Splash) {
                        JSONObject cached = session.restorePageAds(UpdateManager.installedCode(activity));
                        traceSplash(cached == null ? "cache miss, skip startup ads" : "cache hit");
                        TvAdSlot selected = TvAdSlot.select(cached, format.ordinal());
                        activity.runOnUiThread(() -> {
                            if (active != this) return;
                            if (cached == null) homeRequested = true;
                            slot = selected;
                            if (slot == null) close();
                            else if (firstFrameDrawn) initialize();
                        });
                        return;
                    }
                    TvAdSlot selected = TvAdSlot.fetch(session, format.ordinal(), false);
                    activity.runOnUiThread(() -> {
                        if (active != this) return;
                        slot = selected;
                        if (slot == null) { close(); return; }
                        activity.ui.postDelayed(timeout, 15000);
                        initialize();
                    });
                } catch (IOException | JSONException e) {
                    traceSplash("config failed: " + e.getClass().getSimpleName());
                    AppLog.w("TvPageAds", format + " config unavailable");
                    activity.runOnUiThread(this::close);
                }
            });
        }

        void initialize() {
            stage = "Init";
            slot.startTracking(session, format == TvAdSlot.Format.Splash ? "Startup" :
                    format == TvAdSlot.Format.Interstitial ? "Home" : scene);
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

        /** 失败后的资源释放不是一次用户关闭。 */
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
            if (format == TvAdSlot.Format.Splash && onHome) home();
        }

        void splash() {
            traceSplash("preload start");
            splash = new ApexAdxSplash(activity, new ApexAdxSplashRequest(slot.placementId, null, null), new ApexAdxSplashListener() {
                public void onSplashAdSuccessPresent() {
                    homeRequested = true;
                    traceSplash("presented, skip home interstitial");
                    shown();
                }
                public void onSplashAdSuccessLoad(String pid) {
                    if (active != Request.this) return;
                    slot.event("Load");
                    traceSplash("loaded");
                    // 若后台刷新已返回，尊重新开关；此处只看内存，不等待联网。
                    try {
                        TvAdSlot current = TvAdSlot.select(session.cachedPageAds(), format.ordinal());
                        if (current == null || !slot.slotId.equals(current.slotId)
                                || !slot.appId.equals(current.appId) || !slot.placementId.equals(current.placementId)) {
                            traceSplash("slot changed");
                            close();
                            return;
                        }
                    } catch (JSONException invalid) { close(); return; }
                    stage = "Show";
                    activity.addContentView(container, new FrameLayout.LayoutParams(-1, -1));
                    splash.showAd(container);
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
