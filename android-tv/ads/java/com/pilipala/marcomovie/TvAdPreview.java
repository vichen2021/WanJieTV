package com.pilipala.marcomovie;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import com.pilipala.wjcms.CmsAccountClient;
import com.pilipala.wjcms.CmsAccountSession;
import com.pilipala.wjcms.CmsNoticeConfig;
import com.pilipala.wjcms.TvAdSlot;
import java.io.IOException;
import org.json.JSONException;
import org.json.JSONObject;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;
import com.apex.adx.*;
import com.apex.adx.constant.ApexAdxConstants;
import com.apex.adx.domain.ApexAdxError;
import com.apex.adx.domain.ApexAdxNativeData;
import com.apex.adx.listener.*;
import com.apex.adx.req.*;
import java.util.HashMap;
import java.util.List;

/** 一次遥控器选择对应一个预览页，返回即释放本次请求 */
public final class TvAdPreview extends Activity {
    private FrameLayout container;
    private TextView status;
    private ApexAdxReward reward;
    private ApexAdxInterstitial interstitial;
    private ApexAdxSplash splash;
    private ApexAdxBanner banner;
    private ApexAdxNativeAd feed;
    private ApexAdxNativeData material;
    private CmsAccountSession session;
    private String userId;
    private boolean watched, closed;
    private long rewardExpiresAt;
    private String confirmation;
    private TvAdSlot slot;
    private boolean displayed, ended;
    private boolean granted, skipPrompt, returnRequested;
    private boolean scanFallback;
    private String stage = "Init";
    private final Runnable timeout = () -> fail(stage, "Timeout", null, "广告请求超时");

    /** 仅在用户主动选择后初始化，2.3.0 的异步回调成功后才请求广告 */
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        FrameLayout page = new FrameLayout(this);
        setContentView(page);
        status = new TextView(this);
        status.setGravity(Gravity.CENTER);
        status.setTextSize(20);
        status.setText("正在初始化广告服务，按返回键取消");
        page.addView(status, -1, -1);
        // 开屏 SDK 会清空传入的容器，状态和业务视图必须独立。
        container = new FrameLayout(this);
        page.addView(container, -1, -1);
        int index = getIntent().getIntExtra("slot", -1);
        if (index < 0 || index >= TvAdSlot.Format.values().length) { unavailable("未知广告位"); return; }
        String origin = CmsNoticeConfig.origin(this);
        if (origin.isEmpty()) { unavailable("未配置 CMS 网关"); return; }
        session = CmsAccountScreen.session(this);
        status.setText("正在获取 CMS 广告位");
        CmsAccountSession.enqueue(() -> {
            try {
                if (getIntent().getBooleanExtra("playbackReward", false)) {
                    if (session == null || session.displayProfile() == null
                            || !session.displayProfile().id.equals(getIntent().getStringExtra("rewardOwner"))) {
                        runOnUiThread(this::finish);
                        return;
                    }
                    org.json.JSONArray items = new org.json.JSONArray(getIntent().getStringExtra("rewardItems"));
                    slot = TvAdSlot.select(new JSONObject().put("items", items), index);
                } else {
                    slot = TvAdSlot.fetch(session, index, true);
                }
                if (slot == null) { runOnUiThread(() -> unavailable("CMS 未启用此广告位或配置不完整")); return; }
                slot.startTracking(session, getIntent().getBooleanExtra("playbackReward", false) ? "PlaybackReward" : "Preview");
                if (slot.format == TvAdSlot.Format.Reward) {
                    if (session == null || !session.hasSession()) {
                        ended = true;
                        slot.report("Session", "SessionFailed", null);
                        runOnUiThread(() -> complete("请先进入电视首页登录会员账号")); return;
                    }
                    // 与服务端创建的 15 分钟会话一致，重试不延长有效期。
                    rewardExpiresAt = System.currentTimeMillis() + 15 * 60_000L;
                    userId = slot.begin(session);
                    if (getIntent().getBooleanExtra("dailyFull", false)) {
                        runOnUiThread(this::askSkip);
                        return;
                    }
                }
                runOnUiThread(() -> { if (returnRequested) askSkip(); else initialize(); });
            } catch (IOException | JSONException unavailable) {
                ended = true;
                if (slot != null) slot.report("Session", "SessionFailed", null);
                String reason = unavailable instanceof CmsAccountClient.Failure && ((CmsAccountClient.Failure) unavailable).httpStatus > 0
                        ? "HTTP " + ((CmsAccountClient.Failure) unavailable).httpStatus
                        : unavailable instanceof java.net.SocketTimeoutException ? "网络超时" : unavailable.getClass().getSimpleName();
                runOnUiThread(() -> unavailable((slot == null ? "获取广告配置失败 · " : "创建激励会话失败 · ") + reason));
            }
        });
    }

    /** 广告配置和激励会话就绪后才启动 SDK 计时。 */
    private void initialize() {
        if (isFinishing() || isDestroyed()) return;
        status.setText("正在初始化广告服务，按返回键取消");
        status.postDelayed(timeout, slot.format == TvAdSlot.Format.Splash ? 5000 : 15000);
        // SDK 同步抛错与异步失败走同一兜底，不让直看异常阻断扫码。
        try {
            ApexAdx sdk = ApexAdx.getInstance();
            sdk.setDebugEnabled(!getIntent().getBooleanExtra("playbackReward", false));
            sdk.initialize(getApplication(), slot.appId, new ApexAdxInitListener() {
                /** 按本次选择设置个性化推荐，加载失败交回业务入口。 */
                @Override public void onInitSuccess() {
                    if (isFinishing() || isDestroyed()) return;
                    try {
                        sdk.setPersonalizedAdvertisingEnabled(getIntent().getBooleanExtra("personalized", false));
                        status.setText("正在加载广告，按返回键取消");
                        stage = "Load";
                        switch (slot.format) {
                            case Reward: loadReward(); break;
                            case Splash: loadSplash(); break;
                            case Interstitial: loadInterstitial(); break;
                            case Feed: loadFeed(); break;
                            case Banner: loadBanner(); break;
                        }
                    } catch (RuntimeException sdkFailure) {
                        fail("Load", "Sdk", "unknown", "广告加载失败");
                    }
                }
                /** 初始化失败时保留厂商错误码。 */
                @Override public void onInitFailed(int code, String message) {
                    fail("Init", "Sdk", String.valueOf(code), "初始化失败 · " + code);
                }
            });
        } catch (RuntimeException sdkFailure) {
            fail("Init", "Sdk", "unknown", "广告初始化失败");
        }
    }

    /** 正式播放返回本次观看结果，联调预览单独展示服务端到账结果 */
    private void complete(String message) {
        if (isFinishing() || isDestroyed()) return;
        recordClose();
        status.removeCallbacks(timeout);
        setResult(RESULT_OK, new Intent().putExtra("result", message).putExtra("rewardGranted", granted)
                .putExtra("rewardWatched", watched && getIntent().getBooleanExtra("playbackReward", false))
                .putExtra("scanFallback", scanFallback).putExtra("rewardRequestId", slot == null ? null : slot.requestId));
        finish();
    }

    /** 业务直看失败交给播放入口决定是否转扫码，主动取消和联调预览不触发兜底 */
    private void unavailable(String message) {
        scanFallback = getIntent().getBooleanExtra("playbackReward", false) && !granted && !returnRequested;
        complete(message);
    }

    /** 只有厂商明确说明无填充时才归为 NoFill，原始消息不出设备。 */
    private void failed(String phase, ApexAdxError error) {
        boolean empty = error.msg != null && error.msg.contains("无广告返回");
        String code = error.code != null && error.code.matches("[A-Za-z0-9_-]{1,24}") ? error.code : "unknown";
        fail(phase, empty ? "NoFill" : "Sdk", code, (empty ? "无广告返回" : "广告失败") + " · " + code);
    }

    /** 在主线程结束一次预览，晚到的回调和主动取消不产生额外事件。 */
    private void fail(String phase, String reason, String code, String message) {
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            ended = true;
            if (slot != null) slot.report(phase, reason, code);
            unavailable(message);
        });
    }

    /** SDK 关闭和遥控器返回只记录一次，未展示就退出按取消处理。 */
    private void recordClose() {
        if (slot != null && !ended) {
            ended = true;
            slot.event(displayed ? "Close" : "Cancel");
        }
    }

    /** 展示后取消加载计时，避免中断长视频 */
    private void shown() {
        if (ended) return;
        displayed = true;
        slot.event("Show");
        status.removeCallbacks(timeout);
        status.setText("");
    }

    /** SDK 确认观看成功后立即恢复正片，会员领取交给账号队列 */
    private void loadReward() {
        ApexAdxRewardRequest request = new ApexAdxRewardRequest(slot.placementId, userId, null);
        reward = new ApexAdxReward(this, request, new ApexAdxRewardListener() {
            /** 加载成功后再展示，避免退出后弹出广告 */
            @Override public void onVideoAdLoadSuccess(String pid) {
                if (isFinishing() || isDestroyed() || ended) return;
                slot.event("Load"); stage = "Show";
                try { reward.show(null); }
                catch (RuntimeException sdkFailure) { fail("Show", "Sdk", "unknown", "广告展示失败"); }
            }
            /** 开始播放后解除超时 */
            @Override public void onVideoAdPlayStart() { shown(); }
            /** 结束播放不代表奖励有效 */
            @Override public void onVideoAdPlayEnd() { if (!ended) slot.event("PlayEnd"); }
            /** 点击由广告 SDK 处理 */
            @Override public void onVideoAdClicked() { if (!ended) slot.event("Click"); }
            /** 只接受一次有效激励，播放结束和关闭事件本身不放行 */
            @Override public void onVideoRewarded(String id, AdRewardVerify result) {
                if (isFinishing() || isDestroyed() || ended) return;
                if (result == null || !result.isReward() || id == null || id.trim().isEmpty() || watched) return;
                watched = true;
                slot.event("Reward");
                // 正式播放只等待 SDK 的有效观看通知，广告页退出后仍由原账号异步验奖。
                if (getIntent().getBooleanExtra("playbackReward", false)) {
                    session.confirmPlaybackReward(getIntent().getStringExtra("rewardOwner"), slot.requestId, id, rewardExpiresAt);
                    complete("已完成观看");
                    return;
                }
                confirmPreviewReward(id, 0);
            }
            /** 成功回调已交回播放任务，后到的关闭事件不能再触发跳过 */
            @Override public void onVideoAdClosed() {
                if (ended || isFinishing() || isDestroyed()) return;
                // 没有开始播放就被 SDK 关闭时，不能误提示用户消耗月跳过次数。
                if (!displayed && !watched && !returnRequested) {
                    fail("Show", "EmptyMaterial", null, "暂无可播放的广告");
                    return;
                }
                recordClose();
                closed = true;
                if (!watched && getIntent().getBooleanExtra("playbackReward", false)) askSkip();
                else if (!watched) complete("已关闭，未收到有效激励");
                else if (confirmation != null) complete(confirmation);
            }
            /** 处理加载失败 */
            @Override public void onVideoAdLoadError(ApexAdxError e, String pid) { failed("Load", e); }
            /** 处理播放失败 */
            @Override public void onVideoAdPlayError(ApexAdxError e, String pid) { failed("Play", e); }
        });
        reward.loadRewardAd();
    }

    /** 仅联调预览需要等到服务端响应后显示实际到账分钟数 */
    private void confirmPreviewReward(String id, int attempt) {
        CmsAccountSession.enqueue(() -> {
            int minutes;
            try { minutes = session.confirmApex(slot.requestId, id); }
            catch (IOException unavailable) { minutes = -1; }
            if (minutes > 0) session.rewardGranted();
            final int value = minutes;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                // 厂商回调可能晚到，联调页最多补查两次。
                if (value <= 0 && attempt < 2) {
                    status.postDelayed(() -> confirmPreviewReward(id, attempt + 1), 1200);
                    return;
                }
                granted = value > 0;
                confirmation = value > 0 ? "已到账 " + value + " 分钟会员权益"
                        : value == 0 ? "服务端待验奖，请稍后查看会员有效期" : "奖励确认失败，请检查会员状态";
                if (closed) complete(confirmation);
            });
        });
    }

    /** 正式播放入口按返回先询问，联调页维持原关闭行为。 */
    @Override public void onBackPressed() {
        if (isFinishing() || isDestroyed()) return;
        if (getIntent().getBooleanExtra("playbackReward", false)) {
            returnRequested = true;
            if (userId != null) askSkip();
            else status.setText("正在准备领取记录，请稍候");
        } else super.onBackPressed();
    }

    /** 把未完成的原会话交回主页面，复用统一 TV 弹窗确认月额度跳过。 */
    private void askSkip() {
        if (skipPrompt || isFinishing() || isDestroyed()) return;
        skipPrompt = true;
        recordClose();
        status.removeCallbacks(timeout);
        setResult(RESULT_OK, new Intent().putExtra("skipRequestId", slot.requestId));
        finish();
    }

    /** 在独立全屏容器中测试开屏，不阻塞电视端正常启动 */
    private void loadSplash() {
        ApexAdxSplashRequest request = new ApexAdxSplashRequest(slot.placementId, null, null);
        splash = new ApexAdxSplash(this, request, new ApexAdxSplashListener() {
            /** 展示成功后交由 SDK 倒计时 */
            @Override public void onSplashAdSuccessPresent() { shown(); }
            /** 加载成功后由 SDK 自动展示 */
            @Override public void onSplashAdSuccessLoad(String pid) { slot.event("Load"); stage = "Show"; }
            /** 点击由广告 SDK 处理 */
            @Override public void onSplashAdClicked() { if (!ended) slot.event("Click"); }
            /** 开屏关闭回到菜单 */
            @Override public void onSplashClosed() { complete("开屏已关闭"); }
            /** 返回加载错误码 */
            @Override public void onSplashAdFailToLoad(ApexAdxError e, String pid) { failed("Load", e); }
            /** 返回展示错误码 */
            @Override public void onSplashAdShowError(ApexAdxError e, String pid) { failed("Show", e); }
        });
        splash.loadAndShow(container);
    }

    /** 加载并展示一次插屏 */
    private void loadInterstitial() {
        ApexAdxInterstitialRequest request = new ApexAdxInterstitialRequest(slot.placementId, null, null);
        interstitial = new ApexAdxInterstitial(this, request, new ApexAdxInterstitialListener() {
            /** 仅在预览仍有效时展示 */
            @Override public void onInterstitialAdLoadSuccess(String pid) {
                if (isFinishing() || isDestroyed()) {
                    AppLog.i("TvInterstitial", "preview loaded, skipped: page closed");
                    return;
                }
                slot.event("Load"); stage = "Show";
                AppLog.i("TvInterstitial", "preview loaded, calling show");
                interstitial.show(null);
                AppLog.i("TvInterstitial", "preview show returned");
            }
            /** 播放后取消请求超时 */
            @Override public void onInterstitialAdPlayStart() { AppLog.i("TvInterstitial", "preview play started"); shown(); }
            /** 等待关闭回调再返回 */
            @Override public void onInterstitialAdPlayEnd() { if (!ended) slot.event("PlayEnd"); }
            /** 点击由广告 SDK 处理 */
            @Override public void onInterstitialAdClicked() { if (!ended) slot.event("Click"); }
            /** 关闭后返回菜单 */
            @Override public void onInterstitialAdClosed() { complete("插屏已关闭"); }
            /** 返回加载错误码 */
            @Override public void onInterstitialAdLoadError(ApexAdxError e, String pid) { failed("Load", e); }
            /** 返回播放错误码 */
            @Override public void onInterstitialAdPlayError(ApexAdxError e, String pid) { failed("Play", e); }
        });
        AppLog.i("TvInterstitial", "preview load requested");
        interstitial.loadInterstitialAd();
    }

    /** 使用 2.3.0 明确要求的固定高度展示横幅 */
    private void loadBanner() {
        banner = new ApexAdxBanner(this, new ApexAdxBannerListener() {
            /** 给横幅分配底部 90dp 的独立区域 */
            @Override public void onAdLoadSuccess(String pid) {
                if (isFinishing() || isDestroyed()) return;
                int height = Math.round(90 * getResources().getDisplayMetrics().density);
                slot.event("Load"); stage = "Show";
                banner.showBannerAd(container, new FrameLayout.LayoutParams(-1, height, Gravity.BOTTOM));
            }
            /** 提示遥控器退出方式 */
            @Override public void onAdShown() { shown(); status.setText("Banner 已展示，按返回键退出"); }
            /** 点击由广告 SDK 处理 */
            @Override public void onAdClicked() { if (!ended) slot.event("Click"); }
            /** 关闭后释放横幅 */
            @Override public void onAdClosed() { complete("Banner 已关闭"); }
            /** 返回加载错误码 */
            @Override public void onAdLoadError(ApexAdxError e, String pid) { failed("Load", e); }
            /** 刷新沿用同一容器 */
            @Override public void onAdAutoRefreshed() { if (!ended) slot.event("Refresh"); }
            /** 刷新失败时结束测试 */
            @Override public void onAdAutoRefreshFail(ApexAdxError e, String pid) { failed("Refresh", e); }
        });
        banner.loadBannerAd(new ApexAdxBannerRequest(slot.placementId, null, null));
    }

    /** 每次请求一条模板信息流并绑定渲染及关闭回调 */
    private void loadFeed() {
        HashMap<String, Object> options = new HashMap<>();
        options.put(ApexAdxConstants.AD_WIDTH, getResources().getConfiguration().screenWidthDp);
        feed = new ApexAdxNativeAd(this, new ApexAdxNativeRequest(slot.placementId, null, 1, options));
        feed.loadNativeAd(new ApexAdxNativeAdLoadListener() {
            /** 返回加载错误码 */
            @Override public void onError(ApexAdxError e, String pid) { failed("Load", e); }
            /** 仅挂载模板素材，避免空数据导致黑屏 */
            @Override public void onFeedAdLoad(String pid) {
                if (isFinishing() || isDestroyed()) return;
                List<ApexAdxNativeData> items = feed.getNativeListData();
                if (items == null || items.isEmpty()) { fail("Load", "EmptyMaterial", null, "信息流暂无素材"); return; }
                slot.event("Load");
                material = items.get(0);
                if (!material.isExpressAd()) { complete("该素材需自渲染，当前测试模板信息流"); return; }
                // 穿山甲选择不感兴趣时要求宿主主动移除视图。
                material.setDislikeInteractionCallback(TvAdPreview.this, new ApexAdxNativeData.DislikeInteractionCallback() {
                    /** 弹层展示时保留广告 */
                    @Override public void onShow() {}
                    /** 取消时保留广告 */
                    @Override public void onCancel() {}
                    /** 选定原因后移除素材 */
                    @Override public void onSelected(int index, String reason, boolean flag) {
                        container.removeAllViews();
                        complete("信息流已关闭");
                    }
                });
                material.setInteractionListener(new ApexAdxNativeData.NativeAdInteractionListener() {
                    /** 曝光后停止等待 */
                    @Override public void onADExposed() { shown(); }
                    /** 点击由广告 SDK 处理 */
                    @Override public void onADClicked() { if (!ended) slot.event("Click"); }
                    /** 素材已绑定，渲染完成后移除加载提示 */
                    @Override public void onADRenderSuccess(View view, float width, float height) { if (!ended) slot.event("Render"); }
                    /** 返回渲染错误码 */
                    @Override public void onADError(ApexAdxError e) { failed("Render", e); }
                });
                // 依照随包示例，在 render 后获取模板视图。
                stage = "Render";
                material.render();
                View view = material.getExpressAdView();
                if (view == null) fail("Render", "EmptyView", null, "信息流模板视图为空");
                else container.addView(view, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER));
            }
        });
    }

    /** 同时释放信息流素材和请求对象，取消本页定时任务 */
    @Override protected void onDestroy() {
        if (isFinishing()) recordClose();
        status.removeCallbacks(timeout);
        container.removeAllViews();
        if (splash != null) splash.destroy();
        if (reward != null) reward.destroy();
        if (interstitial != null) interstitial.destroy();
        if (banner != null) banner.destroyAd();
        if (material != null) material.destroy();
        if (feed != null) feed.destroy();
        super.onDestroy();
    }
}
