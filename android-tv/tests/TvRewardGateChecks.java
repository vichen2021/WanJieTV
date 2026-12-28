package com.pilipala.marcomovie;

import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.os.Build;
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
        tv.click("星汇助手扫码");
        assert tv.session.scans.size() == 1 && tv.session.skipped == null;
    }

    /** 覆盖系统与构建能力、缺少扫码位、回退、手动跳过、额度以及同集续播 */
    public static void main(String[] args) {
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
        System.out.println("PASS TV cold and queued login, manual logout, offline recovery, direct-first, scan-only, fallback, retries, skip, cancellation and membership");
    }
}

/** 只记录跨页面调用，无 Android 系统和广告 SDK 依赖 */
final class MainActivity {
    final TvRewardGate gate = new TvRewardGate(this);
    final CmsAccountSession session = new CmsAccountSession();
    final MainActivity ui = this;
    boolean installed, cannotLaunch, privateMode;
    int launches, played, generation, toasts, logins;
    AppDialog dialog;
    void post(Runnable task) { task.run(); }
    void postDelayed(Runnable task, long delay) { /* 本测试只查首轮领取结果。 */ }
    boolean isDestroyed() { return false; }
    void toast(String message) { toasts++; }
    MainActivity getPackageManager() { return this; }
    Object resolveActivity(Intent intent, int flags) { return installed ? this : null; }
    /** 只接受正式播放激励请求，并可模拟启动失败 */
    void startActivityForResult(Intent intent, int request) {
        assert intent.target.equals("com.pilipala.marcomovie.TvAdPreview");
        assert intent.getBooleanExtra("playbackReward", false) && intent.extras.get("slot").equals(0);
        assert request == TvRewardGate.DIRECT_REQUEST;
        if (cannotLaunch) throw new ActivityNotFoundException();
        launches++;
    }
    /** 用同一分集检查播放及重试 */
    void play() { gate.before(new Cms.Site(), new Cms.Video(), new Cms.Episode(), () -> played++); }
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
    boolean visible = true;
    void dismiss() { visible = false; }
    boolean isShowing() { return visible; }
    static class Builder {
        final MainActivity tv;
        final AppDialog dialog = new AppDialog();
        Builder(MainActivity tv) { this.tv = tv; }
        Builder setTitle(String value) { return this; }
        Builder setMessage(String value) { return this; }
        Builder setView(Object view) { return this; }
        Builder setPositiveButton(String title, BiConsumer<AppDialog,Integer> listener) { dialog.buttons.put(title, listener); return this; }
        Builder setNegativeButton(String title, BiConsumer<AppDialog,Integer> listener) { dialog.buttons.put(title, listener); return this; }
        Builder setNeutralButton(String title, BiConsumer<AppDialog,Integer> listener) { dialog.buttons.put(title, listener); return this; }
        Builder setOnCancelListener(Consumer<AppDialog> listener) { return this; }
        AppDialog show() { return tv.dialog = dialog; }
    }
}
