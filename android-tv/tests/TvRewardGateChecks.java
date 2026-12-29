package com.pilipala.marcomovie;

import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.os.Build;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.pilipala.wjcms.CmsAccountSession;
import java.util.HashMap;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import org.json.JSONObject;

/** 使用同步账号队列验证真实播放入口的渠道选择与服务端回执 */
final class TvRewardGateChecks {
    private static final int OK = android.app.Activity.RESULT_OK;

    /** 为本次播放准备指定系统、安装包能力与广告位 */
    private static MainActivity start(int api, boolean sdk, String... providers) {
        Build.VERSION.SDK_INT = api;
        MainActivity tv = new MainActivity();
        tv.installed = sdk;
        for (String provider : providers)
            tv.session.items.put(new JSONObject().put("adType", 4).put("provider", provider));
        return tv;
    }

    /** 模拟直看页返回的失败回执，测试原会话是否复用 */
    private static Intent failure() {
        return new Intent().putExtra("scanFallback", true).putExtra("rewardRequestId", "original");
    }

    /** 不支持直看时保留原来的扫码确认页 */
    private static void checkScanOnly(int api, boolean sdk, String... providers) {
        MainActivity tv = start(api, sdk, providers);
        tv.play();
        assert tv.launches == 0 && tv.played == 0;
        assert !tv.dialog.disableContentScroll;
        tv.click("微信扫码");
        assert tv.session.scans.size() == 1 && tv.session.skipped == null;
        assert tv.session.includeCode && tv.session.codes == 1;
        checkCodeLayout(tv.dialog);
    }

    /** AppDialog 按中性、负向、正向渲染，退出在左，初始焦点在右 */
    private static void checkScanButtons(AppDialog dialog) {
        assert dialog.visible && "退出播放".equals(dialog.neutral);
        assert "不方便观看".equals(dialog.negative);
        assert dialog.defaultFocusButton == android.content.DialogInterface.BUTTON_NEGATIVE;
    }

    /** 出码后使用弹窗的可见高度约束图片，不截断二维码 */
    private static void checkCodeLayout(AppDialog dialog) {
        checkScanButtons(dialog);
        LinearLayout body = (LinearLayout) dialog.view;
        assert body.labels.get(0).text.equals("微信扫码打开");
        assert body.media.reserve > 0 && body.media.image.getAdjustViewBounds();
        assert body.media.image.bitmap != null && body.media.image.visibility == View.VISIBLE;
        assert body.media.spinner.visibility == View.GONE;
        assert dialog.disableContentScroll : "滚动容器会让二维码以无限高度测量";
    }

    /** 只有手机已打开才显示成功，等待结果期间不再展示图片 */
    private static void checkScanned(AppDialog dialog, int shown) {
        checkScanButtons(dialog);
        LinearLayout body = (LinearLayout) dialog.view;
        assert body.labels.get(0).text.equals("扫码成功");
        assert body.labels.get(1).text.equals("正在获取观看结果");
        assert body.media.image.bitmap == null && body.media.image.visibility == View.GONE;
        assert body.media.image.displayed == shown && body.media.spinner.visibility == View.VISIBLE;
    }

    /** 服务端选出最终小程序，TV 不按广告位顺序猜测，重试和跳过均复用原请求 */
    private static void checkScanProviders() {
        // 老服务创建时不返回渠道，仍需通过原取码接口获得 Rocom 图片。
        MainActivity only = start(23, false, "apexadx", "Rocom");
        only.session.code.put("provider", "rocom");
        only.play();
        only.click("微信扫码");
        assert only.session.includeCode && only.session.codes == 1;
        assert only.session.polls == 1;
        checkCodeLayout(only.dialog);
        only.session.pollStatus = "completed";
        only.delayed.run();
        assert only.played == 1 && only.session.grants == 1 && only.session.skipped == null;

        // Rocom 无法获知影视账号的共享日额度，TV 应直接提供月跳过，确认前不扣次。
        MainActivity full = start(23, false, "rocom");
        full.session.quota.put("dailyRemaining", 0);
        full.play();
        assert !full.session.includeCode;
        assert full.session.codes == 0 && full.session.polls == 0 && full.session.skipped == null;
        assert !full.dialog.buttons.containsKey("继续观看") && full.played == 0;
        full.click("确认跳过");
        assert full.session.scans.get(0).equals(full.session.skipped) && full.played == 1;

        // 即便 Rocom 排在首位，星汇生成成功时仍以服务端选中的星汇为准。
        MainActivity first = start(30, true, "rocom", "wechat");
        first.session.code.put("provider", "wechat");
        first.play();
        first.click("微信扫码");
        assert first.session.includeCode && first.session.codes == 1;
        assert first.session.scans.size() == 1;
        checkCodeLayout(first.dialog);

        // 直看失败、扫码创建超时、星汇出码失败后由服务端返回 Rocom，始终是一笔奖励。
        MainActivity retry = start(30, true, "apexadx", "wechat", "rocom");
        retry.session.createFailed = true;
        retry.play();
        assert retry.launches == 1 && retry.session.scans.isEmpty();
        retry.gate.onResult(OK, failure());
        assert !retry.dialog.buttons.containsKey("不方便观看") && retry.session.codes == 0;
        retry.session.createFailed = false;
        for (String image : new String[]{"", "AA==", "!"}) {
            retry.session.code.put("imageBase64", image);
            retry.click("重试");
            assert retry.session.polls == 0 && retry.played == 0;
        }
        retry.session.code.put("provider", "rocom").put("imageBase64", "AQ==");
        retry.click("重试");
        assert retry.session.polls == 1;
        checkCodeLayout(retry.dialog);
        assert retry.session.scans.size() == 5 && retry.session.scans.stream().allMatch("original"::equals);
        retry.click("不方便观看");
        assert retry.session.skipped == null;
        retry.click("确认跳过");
        assert "original".equals(retry.session.skipped) && retry.played == 1;
    }

    /** 两个渠道都能随单返回链接，旧星汇取图回退也能接收 Rocom 链接 */
    private static void checkQrLinks() {
        for (String provider : new String[]{"wechat", "rocom"}) {
            String url = "https://qr.example.com/" + provider + "/0123456789abcdef0123456789abcdef";
            MainActivity tv = start(23, false, "wechat", "rocom");
            tv.session.created.put("provider", provider).put("qrUrl", url);
            tv.play();
            tv.click("微信扫码");
            assert tv.session.codes == 0 && tv.session.polls == 1;
            assert url.equals(TvQrInputHelper.last);
            checkCodeLayout(tv.dialog);
        }
        MainActivity fallback = start(23, false, "wechat", "rocom");
        String url = "https://qr.example.com/rocom/abcdef0123456789abcdef0123456789";
        fallback.session.code.put("provider", "rocom").put("qrUrl", url).remove("imageBase64");
        fallback.play();
        fallback.click("微信扫码");
        assert fallback.session.codes == 1 && fallback.session.polls == 1;
        assert url.equals(TvQrInputHelper.last);
        checkCodeLayout(fallback.dialog);

        MainActivity opened = start(23, false, "wechat", "rocom");
        opened.session.code.put("scanned", true).put("status", "pending").remove("imageBase64");
        opened.play();
        opened.click("微信扫码");
        assert opened.session.codes == 1 && opened.session.polls == 1;
        checkScanned(opened.dialog, 0);

        MainActivity invalid = start(23, false, "rocom");
        invalid.session.created.put("qrUrl", "http://qr.example.com/invalid");
        invalid.play();
        invalid.click("微信扫码");
        assert invalid.dialog.buttons.containsKey("重试") && invalid.session.polls == 0;
    }

    /** 创建时返回 Rocom 图片则直接展示，取图失败只能由用户选择重试或跳过 */
    private static void checkInlineCode() {
        MainActivity tv = start(23, false, "wechat", "rocom");
        tv.session.created.put("provider", "rocom").put("imageBase64", "AQ==");
        tv.play();
        tv.click("微信扫码");
        assert tv.session.includeCode && tv.session.codes == 0 && tv.session.polls == 1;
        checkCodeLayout(tv.dialog);
        tv.session.pollStatus = "completed";
        tv.delayed.run();
        assert tv.played == 1 && tv.session.grants == 1;

        // 直看失败的原请求包含渠道但没有图片，不能再自动 GET，也不能误报创建失败。
        MainActivity retry = start(30, true, "apexadx", "rocom");
        retry.session.created.put("provider", "rocom");
        retry.play();
        retry.gate.onResult(OK, failure());
        assert retry.dialog.buttons.containsKey("不方便观看");
        retry.session.created.put("imageBase64", "AA==");
        retry.click("重试");
        assert retry.session.codes == 0 && retry.session.polls == 0 && retry.played == 0;
        assert retry.session.scans.size() == 2 && retry.session.scans.stream().allMatch("original"::equals);
        retry.click("不方便观看");
        assert retry.session.skipped == null;
        retry.click("确认跳过");
        assert "original".equals(retry.session.skipped) && retry.played == 1;
    }

    /** 取码、亮码和手机打开复用同一弹窗，弱网不堆积轮询，到账先续播再刷新资料 */
    private static void checkScannedPlayback() {
        MainActivity tv = start(30, false, "rocom");
        tv.session.pollTime = 350;
        tv.play();
        tv.holdPosts = true;
        tv.click("微信扫码");
        AppDialog original = tv.dialog;
        checkScanButtons(original);
        LinearLayout body = (LinearLayout) original.view;
        assert body.labels.get(0).text.equals("正在获取二维码");
        assert body.media.spinner.visibility == View.VISIBLE && body.media.image.displayed == 0;
        tv.holdPosts = false;
        for (Runnable task : tv.held) task.run();
        assert tv.dialog == original && tv.delay == 650 && tv.session.polls == 1;
        checkCodeLayout(original);

        tv.session.poll.put("scanned", true);
        tv.session.pollTime = 1300;
        tv.delayed.run();
        assert tv.dialog == original && tv.delay == 250 && tv.session.polls == 2 && tv.played == 0;
        checkScanned(original, 1);
        tv.session.pollFailed = true;
        tv.delayed.run();
        assert tv.delay == 2000 && tv.session.polls == 3 && tv.played == 0;
        tv.session.pollFailed = false;
        tv.session.poll.remove("scanned");
        tv.delayed.run();
        assert tv.dialog == original;
        checkScanned(original, 1);

        // 已经扫码时选择继续观看，直接等待同一笔会话，不能先显示一帧旧码。
        Runnable stale = tv.delayed;
        tv.click("不方便观看");
        assert tv.session.skipped == null;
        tv.click("继续观看");
        assert tv.session.scans.size() == 1 && tv.session.codes == 1 && tv.session.polls == 5;
        checkScanned(tv.dialog, 0);
        stale.run();
        assert tv.session.polls == 5;
        tv.session.pollStatus = "completed";
        tv.delayed.run();
        assert tv.played == 1 && tv.grantsAtPlay == 0 && tv.session.grants == 1 && !tv.dialog.visible;
    }

    /** 退出播放随时可用，关闭后在途回执、定时器和旧页面均不能重开扫码或续播 */
    private static void checkScanExit() {
        MainActivity loading = start(23, false, "wechat");
        loading.play();
        CmsAccountSession.beforeWork = () -> loading.click("退出播放");
        loading.click("微信扫码");
        assert !loading.dialog.visible && loading.session.scans.isEmpty() && loading.played == 0;

        for (boolean opened : new boolean[]{false, true}) {
            MainActivity tv = start(23, false, "rocom");
            tv.session.created.put("scanned", opened);
            tv.play();
            tv.click("微信扫码");
            if (opened) {
                assert tv.session.codes == 0;
                checkScanned(tv.dialog, 0);
            } else checkCodeLayout(tv.dialog);
            tv.holdPosts = true;
            if (opened) tv.session.pollStatus = "completed";
            else tv.session.poll.put("scanned", true);
            tv.delayed.run();
            tv.click("退出播放");
            for (Runnable task : tv.held) task.run();
            tv.delayed.run();
            assert !tv.dialog.visible && tv.played == 0 && tv.session.polls == 2 && tv.session.skipped == null;
        }
    }

    /** 创建、出码或轮询时出现终态均须停止后续请求，只有到账才放行 */
    private static void checkScanEnd() {
        for (String status : new String[]{"completed", "failed", "cancelled", "expired"}) {
            for (int stage = 0; stage < 3; stage++) {
                MainActivity tv = start(30, true, "rocom");
                if (stage == 0) tv.session.status = status;
                else if (stage == 1) tv.session.code.put("status", status).remove("imageBase64");
                else tv.session.pollStatus = status;
                tv.play();
                tv.click("微信扫码");
                int granted = status.equals("completed") ? 1 : 0;
                assert tv.played == granted && tv.session.grants == granted && tv.session.skipped == null;
                assert tv.session.codes == (stage > 0 ? 1 : 0) && tv.session.polls == (stage == 2 ? 1 : 0);
                if (status.equals("failed") || status.equals("expired")) {
                    assert tv.dialog.visible && tv.dialog.buttons.containsKey("重新扫码");
                    String old = tv.session.scans.get(0);
                    tv.session.status = tv.session.pollStatus = "pending";
                    tv.session.code.put("status", "pending").put("imageBase64", "YQ==");
                    if (stage == 0) {
                        tv.click("退出播放");
                        assert tv.session.scans.size() == 1 && tv.played == 0;
                    } else if (stage == 1) {
                        tv.click("重新扫码");
                        assert tv.session.scans.size() == 2 && !old.equals(tv.session.scans.get(1));
                        assert tv.session.skipped == null && tv.dialog.visible;
                    } else {
                        tv.click("不方便观看");
                        assert !tv.session.includeCode && tv.session.skipped == null && tv.played == 0;
                        tv.click("确认跳过");
                        assert tv.played == 1 && tv.session.skipped.equals(tv.session.scans.get(1));
                        assert !old.equals(tv.session.skipped);
                    }
                } else {
                    assert !tv.dialog.visible && tv.toasts == 1 - granted;
                }
            }
        }
    }

    /** 创建期间按返回只提示一次，离页后才收到的出码和跳过回执不得放行新分集 */
    private static void checkDelayedScan() {
        MainActivity back = start(23, false, "rocom");
        back.play();
        CmsAccountSession.beforeWork = () -> back.click("不方便观看");
        back.click("微信扫码");
        assert !back.session.includeCode;
        assert back.session.quotas == 2 && back.session.codes == 0 && back.session.skipped == null;
        back.click("继续观看");
        assert back.session.includeCode;
        assert back.session.scans.get(0).equals(back.session.scans.get(1));

        // 让服务端到账的 UI 回调晚于下一次播放请求，复现账号队列与页面切换的交错。
        for (boolean skip : new boolean[]{false, true}) {
            MainActivity tv = start(30, false, "rocom");
            tv.play();
            if (skip) {
                tv.click("微信扫码");
                tv.click("不方便观看");
            } else tv.session.code.put("status", "completed");
            tv.holdPosts = true;
            tv.click(skip ? "确认跳过" : "微信扫码");
            tv.holdPosts = false;
            tv.generation++;
            tv.play();
            for (Runnable task : tv.held) task.run();
            assert tv.played == 0 && tv.dialog.visible && tv.dialog.buttons.containsKey("微信扫码");
        }
    }

    /** 慢请求只显示一个品牌动画，切入直看、超时或离页时都要清掉 */
    private static void checkWaiting() {
        MainActivity slow = start(30, true, "apexadx");
        slow.reduced = true;
        CmsAccountSession.beforeWork = slow::waitForData;
        slow.play();
        assert slow.launches == 1 && slow.root.spinner == null;

        MainActivity timeout = start(30, true, "apexadx");
        timeout.session.configTimeout = true;
        CmsAccountSession.beforeWork = timeout::waitForData;
        timeout.play();
        assert timeout.root.spinner == null && timeout.toasts == 1 && timeout.launches == 0;

        // 离开详情页后旧请求不能在新页面弹广告。
        MainActivity left = start(30, true, "apexadx");
        CmsAccountSession.beforeWork = () -> { left.waitForData(); left.generation++; };
        left.play();
        assert left.root.spinner == null && left.launches == 0 && left.played == 0;

        // 快请求先返回，延迟任务不能在广告已打开后补上动画。
        MainActivity quick = start(30, true, "apexadx");
        quick.play();
        quick.delayed.run();
        assert quick.root.spinner == null && quick.launches == 1;
    }

    /** 覆盖加载反馈、渠道选择、回退、手动跳过、额度以及同集续播 */
    public static void main(String[] args) {
        checkWaiting();
        checkScanProviders();
        checkInlineCode();
        checkQrLinks();
        checkScannedPlayback();
        checkScanExit();
        checkScanEnd();
        checkDelayedScan();
        // 未打开「我的」就点播，先恢复账号，按恢复后的身份获取广告位和额度。
        MainActivity cold = start(32, true, "apexadx");
        cold.session.signed = false;
        cold.play();
        assert cold.session.recoveries == 1 && cold.session.configSigned && cold.session.quotas == 1;
        assert cold.launches == 1 && cold.logins == 0 && cold.dialog == null;
        cold.gate.onResult(OK, new Intent().putExtra("rewardGranted", true));
        cold.play();
        assert cold.played == 2 && cold.session.quotas == 1;

        // 启动任务恰好先于播放任务恢复账号，不能把正常恢复误判成切号或再登一次。
        MainActivity queued = start(32, true, "apexadx");
        queued.session.signed = false;
        queued.session.quota.put("isMember", true);
        CmsAccountSession.beforeWork = () -> queued.session.signed = true;
        queued.play();
        queued.play();
        assert queued.session.recoveries == 0 && queued.session.quotas == 1;
        assert queued.played == 2 && queued.logins == 0 && queued.launches == 0;

        MainActivity offline = start(32, true, "apexadx");
        offline.session.signed = false;
        offline.session.offline = true;
        offline.play();
        assert offline.played == 0 && offline.launches == 0 && offline.logins == 0;
        assert offline.toasts == 1 && offline.session.quotas == 0 && offline.dialog == null;
        offline.session.offline = false;
        offline.play();
        assert offline.launches == 1 && offline.session.quotas == 1;

        MainActivity manual = start(32, true, "apexadx");
        manual.session.signed = false;
        manual.session.signedOut = true;
        manual.play();
        assert manual.session.recoveries == 1 && manual.logins == 0 && manual.played == 0;
        manual.click("退出播放");
        assert manual.logins == 0;
        manual.play();
        manual.click("前往登录");
        assert manual.logins == 1 && manual.session.quotas == 0;

        MainActivity hidden = start(32, true, "apexadx");
        hidden.privateMode = true;
        hidden.session.signed = false;
        hidden.play();
        assert hidden.session.recoveries == 0 && hidden.played == 1;

        // SDK 观看成功立即运行原播放任务，同集重试、重复回执都不能再次触发广告或授予会员。
        MainActivity watched = start(30, true, "apexadx", "wechat");
        Intent success = new Intent().putExtra("rewardWatched", true);
        watched.play();
        watched.gate.onResult(OK, success);
        watched.gate.onResult(OK, success);
        assert watched.played == 1 && watched.session.grants == 0 && watched.dialog == null;
        watched.play();
        assert watched.played == 2 && watched.launches == 1 && watched.session.quotas == 1;
        assert watched.session.scans.isEmpty() && watched.session.skipped == null;
        // 另一个分集仍需按账号当前权益判断，原页面失效后不能误播。
        Cms.Episode next = new Cms.Episode();
        next.name = "next";
        watched.gate.before(new Cms.Site(), new Cms.Video(), next, () -> watched.played++);
        assert watched.launches == 2 && watched.session.quotas == 2;
        watched.generation++;
        watched.gate.onResult(OK, success);
        assert watched.played == 2;

        MainActivity direct = start(26, true, "apexadx");
        direct.play();
        assert direct.launches == 1 && direct.dialog == null && direct.toasts == 0;
        direct.gate.onResult(OK, failure());
        assert direct.session.scans.isEmpty() && direct.session.skipped == null && direct.played == 0;
        direct.click("重试直看");
        assert direct.launches == 2;
        direct.gate.onResult(OK, failure());
        direct.click("退出播放");
        assert direct.played == 0 && direct.session.grants == 0;
        direct.play();
        direct.gate.onResult(OK, new Intent().putExtra("rewardGranted", true));
        direct.play();
        assert direct.launches == 3 && direct.played == 2;

        MainActivity both = start(35, true, "wechat", "apexadx");
        both.play();
        assert both.launches == 1 && both.dialog == null && both.session.scans.isEmpty();
        both.gate.onResult(OK, failure());
        assert both.session.scans.size() == 1 && both.session.scans.get(0).equals("original");
        assert both.session.skipped == null && both.played == 0;
        both.click("不方便观看");
        both.click("继续观看");
        assert both.launches == 1 && both.session.scans.size() == 2;
        assert both.session.scans.get(1).equals("original");
        both.click("不方便观看");
        both.click("确认跳过");
        assert "original".equals(both.session.skipped) && both.played == 1;

        // 旧系统、装扫码包的新系统、后台只开扫码，均保留手动扫码入口。
        checkScanOnly(23, false, "apexadx", "wechat");
        checkScanOnly(25, true, "apexadx", "wechat");
        checkScanOnly(30, false, "apexadx", "wechat");
        checkScanOnly(30, true, "wechat");
        MainActivity legacy = start(23, false, "apexadx");
        legacy.play();
        assert legacy.launches == 0 && legacy.played == 0 && legacy.toasts == 1;

        MainActivity retry = start(30, true, "apexadx", "wechat");
        retry.cannotLaunch = true;
        retry.session.codeFailed = true;
        retry.play();
        assert retry.session.scans.size() == 1 && retry.session.skipped == null && retry.played == 0;
        retry.session.codeFailed = false;
        retry.click("重试");
        assert retry.session.scans.get(0).equals(retry.session.scans.get(1));
        assert retry.session.grants == 0 && retry.played == 0;

        MainActivity back = start(26, true, "apexadx");
        back.play();
        back.gate.onResult(OK, new Intent().putExtra("skipRequestId", "return"));
        assert back.session.skipped == null && back.session.scans.isEmpty();
        back.click("继续观看");
        assert back.launches == 2;
        back.session.quota.put("dailyRemaining", 0);
        back.gate.onResult(OK, new Intent().putExtra("skipRequestId", "second"));
        assert !back.dialog.buttons.containsKey("继续观看");
        back.click("确认跳过");
        assert "second".equals(back.session.skipped) && back.played == 1;

        MainActivity completed = start(30, true, "wechat", "apexadx");
        completed.play();
        completed.session.status = "completed";
        completed.gate.onResult(OK, failure());
        assert completed.played == 1 && completed.session.grants == 1 && completed.session.skipped == null;

        MainActivity stopped = start(26, true, "apexadx", "wechat");
        stopped.play();
        stopped.gate.onResult(0, null);
        assert stopped.session.scans.isEmpty() && stopped.played == 0;
        stopped.play();
        stopped.session.owner.id = "other";
        stopped.gate.onResult(OK, success);
        assert stopped.played == 0;

        MainActivity vip = start(26, true, "apexadx");
        vip.session.quota.put("isMember", true);
        vip.play();
        assert vip.played == 1 && vip.launches == 0;
        MainActivity off = start(26, true);
        off.play();
        assert off.played == 1 && off.launches == 0 && off.session.grants == 0;
        System.out.println("PASS TV cold and queued login, manual logout, offline recovery, direct-first, WeChat/Rocom, terminal states, retries, skip, cancellation and membership");
    }
}

/** 只记录跨页面调用，无 Android 系统和广告 SDK 依赖 */
final class MainActivity {
    static final int WHITE = 0xfff5f5f7;
    final TvRewardGate gate = new TvRewardGate(this);
    final CmsAccountSession session = new CmsAccountSession();
    final MainActivity ui = this;
    final android.widget.FrameLayout root = new android.widget.FrameLayout();
    Runnable delayed;
    long delay;
    int grantsAtPlay;
    boolean installed, cannotLaunch, privateMode, reduced;
    int launches, played, generation, toasts, logins;
    AppDialog dialog;
    boolean holdPosts;
    final java.util.List<Runnable> held = new java.util.ArrayList<>();
    /** 可延后处理旧页面的回执，默认仍立即执行 */
    void post(Runnable task) { if (holdPosts) held.add(task); else task.run(); }
    /** 手动触发等待反馈，扫码轮询仍只查首轮 */
    void postDelayed(Runnable task, long delay) { delayed = task; this.delay = delay; }
    int dp(int value) { return value; }
    LinearLayout vertical() { return new LinearLayout(); }
    void gap(LinearLayout parent, int value) {}
    /** 记录原地变化的标题和说明 */
    TextView text(String value, int size, int color) {
        TextView label = new TextView();
        label.setText(value);
        return label;
    }
    /** 模拟播放前检查未返回，确保没有提示文字或提前弹窗 */
    void waitForData() {
        assert root.spinner == null;
        delayed.run();
        assert root.spinner != null && launches == 0 && dialog == null && toasts == 0;
    }
    boolean isDestroyed() { return false; }
    void toast(String message) { toasts++; }
    MainActivity getPackageManager() { return this; }
    Object resolveActivity(Intent intent, int flags) { return installed ? this : null; }
    /** 只接受正式播放激励请求，并可模拟启动失败 */
    void startActivityForResult(Intent intent, int request) {
        assert root.spinner == null;
        assert intent.target.equals("com.pilipala.marcomovie.TvAdPreview");
        assert intent.getBooleanExtra("playbackReward", false) && intent.extras.get("slot").equals(0);
        assert intent.getBooleanExtra("reducedMotion", !reduced) == reduced;
        assert request == TvRewardGate.DIRECT_REQUEST;
        if (cannotLaunch) throw new ActivityNotFoundException();
        launches++;
    }
    /** 用同一分集检查播放及重试 */
    void play() { gate.before(new Cms.Site(), new Cms.Video(), new Cms.Episode(), () -> {
        grantsAtPlay = session.grants;
        played++;
    }); }
    /** 点击可见对话框中的按钮 */
    void click(String label) {
        assert dialog != null && dialog.buttons.containsKey(label) : label;
        AppDialog current = dialog;
        current.dismiss();
        current.buttons.get(label).accept(current, 0);
    }
}

final class Cms {
    static class Site { String key = "site"; }
    static class Video { String id = "video"; }
    static class Episode { String name = "episode"; }
}

final class CmsAccountScreen {
    static CmsAccountSession session(MainActivity tv) { return tv.session; }
    static void open(MainActivity tv) { tv.logins++; }
}

class AppDialog {
    final Map<String, BiConsumer<AppDialog,Integer>> buttons = new HashMap<>();
    String title, neutral, negative;
    Object view;
    boolean disableContentScroll;
    int defaultFocusButton;
    boolean visible = true;
    void dismiss() { visible = false; }
    boolean isShowing() { return visible; }
    static class Builder {
        final MainActivity tv;
        final AppDialog dialog = new AppDialog();
        Builder(MainActivity tv) { this.tv = tv; }
        /** 记录实际展示的弹窗标题 */
        Builder setTitle(String value) { dialog.title = value; return this; }
        Builder setMessage(String value) { return this; }
        /** 记录实际传入的扫码视图 */
        Builder setView(Object view) { dialog.view = view; return this; }
        /** 记录内容区是否受弹窗高度约束 */
        Builder setDisableContentScroll(boolean value) { dialog.disableContentScroll = value; return this; }
        /** 记录遥控器初始焦点 */
        Builder setDefaultFocusButton(int which) { dialog.defaultFocusButton = which; return this; }
        Builder setPositiveButton(String title, BiConsumer<AppDialog,Integer> listener) { dialog.buttons.put(title, listener); return this; }
        Builder setNegativeButton(String title, BiConsumer<AppDialog,Integer> listener) { dialog.negative = title; dialog.buttons.put(title, listener); return this; }
        Builder setNeutralButton(String title, BiConsumer<AppDialog,Integer> listener) { dialog.neutral = title; dialog.buttons.put(title, listener); return this; }
        Builder setOnCancelListener(Consumer<AppDialog> listener) { return this; }
        AppDialog show() { return tv.dialog = dialog; }
    }
}
