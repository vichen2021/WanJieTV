package com.pilipala.marcomovie;

import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.widget.Button;
import com.pilipala.wjcms.*;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;

/** 运行正式手机分流与 UI 决策；宿主仅提供内存偏好、可控窗口和会话状态 */
public final class MobileProductChecks {
    private static int passed;
    /** 只在断言成功后记录用例名称，便于逐条核对工单证据 */
    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
        System.out.println("PASS " + (++passed) + ": " + label);
    }
    private static void inject(String name, Object value) throws Exception {
        Field f = CmsAccountScreen.class.getDeclaredField(name);
        f.setAccessible(true);
        f.set(null, value);
    }
    private static void flush() throws Exception { WatchHistory.callOnStorageExecutor(() -> null); }

    public static void main(String[] args) throws Exception {
        for (int status : new int[]{403, 404, 429, 503})
            check(MobileProductData.httpStatusPreserved(status), "启动与片库 HTTP 状态保留：" + status);
        check(MobileCmsStartup.canRetry(new java.net.SocketTimeoutException()), "五秒连接超时可自动重试");
        check(MobileCmsStartup.canRetry(new java.net.UnknownHostException()), "暂时无法解析域名可恢复");
        check(MobileCmsStartup.canRetry(new java.net.ConnectException()), "网络连接失败可恢复");
        check(MobileCmsStartup.canRetry(MobileProductData.httpFailure(503)), "服务暂不可用可重试");
        check(MobileCmsStartup.canRetry(MobileProductData.httpFailure(429)), "限流使用有界延迟重试");
        check(!MobileCmsStartup.canRetry(MobileProductData.httpFailure(403)), "授权拒绝不自动重试");
        check(!MobileCmsStartup.canRetry(MobileProductData.httpFailure(404)), "发布路径错误不自动重试");
        check(!MobileCmsStartup.canRetry(new javax.net.ssl.SSLHandshakeException("invalid")), "TLS 校验失败不降级或重试");
        check(!MobileCmsStartup.canRetry(new java.io.IOException("invalid catalog")), "配置格式错误不伪装成网络故障");
        check(MobileProductData.startupFailureReported(), "启动请求失败传递到平台诊断回调");
        MainActivity a = new MainActivity();
        a.pack.edition = "mobile";
        check(NoticeScreen.isConfigured(a, MobileProductData.ORIGIN), "手机包、edition 与 HTTPS 匹配");
        a.pack.edition = "tv";
        check(!NoticeScreen.isConfigured(a, MobileProductData.ORIGIN), "同名其它发行版拒绝");
        a.pack.edition = null;
        check(!NoticeScreen.isConfigured(a, MobileProductData.ORIGIN), "缺少元数据拒绝");
        a.pack.edition = "mobile"; a.pack.pkg = "com.example.other";
        check(!NoticeScreen.isConfigured(a, MobileProductData.ORIGIN), "同 edition 错误包拒绝");
        a.pack.pkg = "com.pilipala.marcomovie";
        check(!NoticeScreen.isConfigured(a, "http://video.example.invalid"), "非 HTTPS 拒绝");
        check("android-mobile".equals(CmsAccountScreen.PLATFORM), "后台发行键");

        CmsAccountSession account = new CmsAccountSession();
        inject("session", account);
        inject("appServices", MobileProductData.services(CmsAccountScreen.PLATFORM));
        check(CmsLibraryScreen.localPrefs(a) == a.prefs, "无产品配置的原版不改库");
        a.cmsOriginSupplied = true;
        check(CmsLibraryScreen.localPrefs(a) == null, "错包不读旧版和游客库");
        a.cmsConfigured = true;
        check(!BackupManager.includeUserData(a, Prefs.FAVORITES) && !BackupManager.includeUserData(a, Prefs.WATCH_HISTORY)
                && BackupManager.includeUserData(a, Prefs.SELECTED_SITE), "配置备份排除无归属记录，保留普通配置");
        SharedPreferences guest = CmsLibraryScreen.localPrefs(a);
        check(guest != null && guest != a.prefs && "guest".equals(CmsLibraryScreen.playbackOwner(a)), "游客独立库");
        Cms.Video video = new Cms.Video(); video.id = "decafbad-1234-5678-9abc-def012345678"; video.title = "本地样片";
        CloudSyncDialog.toggleFavoriteWithTombstone(a, "cinema", video, null); flush();
        check(Favorites.contains(CmsLibraryScreen.localFavorites(a), "cinema", video.id), "游客收藏立即可读");
        check(!a.prefs.contains(Prefs.FAVORITES) && !guest.contains(Prefs.SYNC_TOMBSTONES), "不写旧库、不生成云删除标记");
        WatchHistory.Entry e = new WatchHistory.Entry(); e.site = "cinema"; e.id = video.id; e.title = video.title;
        e.position = 35000; e.duration = 120000; e.updated = 1;
        CmsLibraryScreen.record(a, e, "guest", null); flush();
        check(WatchHistory.read(guest.getString(Prefs.WATCH_HISTORY, "[]")).get(0).position == 35000, "游客有离线进度");
        String previous = guest.getString(Prefs.WATCH_HISTORY, "");
        SettingsScreen.restoreSettings(a, new org.json.JSONObject().put(Prefs.WATCH_HISTORY, "[]").put(Prefs.FAVORITES, "[]"));
        flush();
        check(previous.equals(guest.getString(Prefs.WATCH_HISTORY, "")) && !a.prefs.contains(Prefs.FAVORITES),
                "实际配置还原没有清空游客历史或写入旧收藏");
        check(AiCinemaCopilot.collectLocalTasteSummary(a).isEmpty(), "产品片库不作为外部助手的偏好输入");
        account.saved = true;
        check(CmsLibraryScreen.accountLibrary(a) && CmsLibraryScreen.playbackOwner(a).isEmpty(), "离线恢复中不是游客或已验证会员");
        check(CmsLibraryScreen.localPrefs(a) == null && "[]".equals(CmsLibraryScreen.localFavorites(a)), "待校验不能读游客收藏历史");
        CloudSyncDialog.clearHistoryWithTombstone(a, null);
        CloudSyncDialog.removeFavoriteWithTombstone(a, "cinema", video.id, null);
        e.position = 56000; CmsLibraryScreen.record(a, e, "guest", null); flush();
        check(previous.equals(guest.getString(Prefs.WATCH_HISTORY, "")) && guest.contains(Prefs.FAVORITES), "旧游客播放和清理不能改待校验账号");
        account.verified = "A"; String start = CmsLibraryScreen.playbackOwner(a);
        check("member:A".equals(start) && CmsLibraryScreen.localPrefs(a) == null, "已验证会员不落地");
        Cms.Site site = new Cms.Site(); site.key = "cinema"; site.api = MobileProductData.VOD;
        a.config = a.officialConfig = new Cms.Config(); a.config.sites.add(site); a.configOrigin = MobileProductData.CONFIG;
        check(!CatalogScreen.hasAlternativeHistorySources(a, "unavailable"), "产品续播失败不自动跨来源搜索片名");
        CmsLibrary.Item official = CmsLibraryScreen.item(a, site, video.id);
        check(official != null, "真正的本端发布配置、站点与 API 可入会员库");
        site.api = "https://third.example.invalid/vod";
        check(CmsLibraryScreen.item(a, site, video.id) == null, "同名站的第三方 API 不可入库");
        site.api = MobileProductData.VOD; a.config = new Cms.Config(); a.config.sites.add(site);
        check(CmsLibraryScreen.item(a, site, video.id) == null, "手动导入同名配置不可入会员库");
        a.config = a.officialConfig;
        check(CmsLibraryScreen.item(a, new Cms.Site(), video.id) == null, "未下发站点不可入库");
        check(CmsLibraryScreen.item(a, site, "42") == null, "非法影片标识不可入库");
        CmsLibraryScreen.record(a, e, start, null);
        check(CmsAccountSession.queued == null, "非官方影片不产生账号上报");
        CmsLibraryScreen.record(a, e, start, official);
        check(CmsAccountSession.queued != null, "合法会员进度入共享工作队列");
        account.verified = "B"; CmsAccountSession.drain();
        CmsLibraryScreen.record(a, e, start, official);
        check(CmsAccountSession.queued == null && "member:B".equals(CmsLibraryScreen.playbackOwner(a)), "队列与随后回调都不能把 A 的进度写给 B");
        a.privateMode = true;
        check(CmsLibraryScreen.localPrefs(a) == null && CmsLibraryScreen.item(a, site, video.id) == null, "隐私空间不读片库");
        a.privateMode = false; account.saved = false; account.verified = "";
        check(Favorites.contains(CmsLibraryScreen.localFavorites(a), "cinema", video.id) && previous.equals(guest.getString(Prefs.WATCH_HISTORY, "")), "注销后原游客数据可见且未被账号改动");
        CloudSyncDialog.removeHistoryWithTombstone(a, e.key(), null);
        CloudSyncDialog.removeFavoriteWithTombstone(a, "cinema", video.id, null); flush();
        check(WatchHistory.read(guest.getString(Prefs.WATCH_HISTORY, "[]")).isEmpty() && !Favorites.contains(CmsLibraryScreen.localFavorites(a), "cinema", video.id), "离线删除游客历史与收藏");
        CmsLibraryScreen.record(a, e, "guest", null); flush(); CloudSyncDialog.clearHistoryWithTombstone(a, null); flush();
        check("[]".equals(guest.getString(Prefs.WATCH_HISTORY, "")) && !guest.contains(Prefs.SYNC_TOMBSTONES) && !a.prefs.contains(Prefs.WATCH_HISTORY), "清空游客历史不波及旧库或云");

        MobileCmsStartup startup = new MobileCmsStartup();
        startup.received(a, MobileProductData.info(false, true, ""));
        check(a.appDialog == null, "窗口未就绪延后展示");
        a.foreground = a.layoutReady = a.focus = true; a.privateMode = true;
        startup.showIfReady(a); check(a.appDialog == null, "隐私空间不弹产品提示");
        a.privateMode = false; startup.showIfReady(a);
        check("应用公告".equals(a.appDialog.title) && a.appDialog.message.contains("公告正文") && !a.appDialog.cancelable, "强制公告可读且不可取消");
        a.appDialog.positive.onClick(a.appDialog, -1); a.appDialog.dismiss(); startup.showIfReady(a);
        check(startup.noticesRead && a.appDialog == null, "确认后不重复展示");
        startup = new MobileCmsStartup(); startup.received(a, MobileProductData.info(false, false, ""));
        check(a.appDialog.cancelable, "仅置顶公告允许取消"); a.appDialog.cancel(); startup.showIfReady(a);
        check(a.appDialog == null, "跳过置顶公告不打扰本次启动");
        startup = new MobileCmsStartup(); startup.received(a, MobileProductData.info(true, true, "https://third.example.invalid/file"));
        check("需要更新".equals(a.appDialog.title) && a.appDialog.message.contains("原下载渠道") && a.appDialog.positiveLabel == null && !a.appDialog.cancelable, "强更优先，异源下载不可用时只留原渠道说明及退出");
        a.appDialog.negative.onClick(a.appDialog, -2); check(a.exited, "强更无地址也可退出");
        a.appDialog.dismiss(); a.exited = false;
        String download = MobileProductData.ORIGIN + "/downloads/mobile";
        startup = new MobileCmsStartup(); startup.received(a, MobileProductData.info(true, true, download));
        AppDialog update = a.appDialog;
        check("在浏览器更新".equals(update.positiveLabel) && !update.cancelable, "正式同源地址提供浏览器更新");
        update.browser.performClick();
        check(download.equals(a.opened) && update == a.appDialog, "仅发起同源浏览器意图，强更仍有效");
        a.browserAvailable = false; a.opened = ""; update.browser.performClick();
        check(a.opened.isEmpty() && a.lastToast.contains("原下载渠道") && update == a.appDialog, "无浏览器不崩溃、不放行");
        System.out.println("PASS: " + passed + " mobile product behavior assertions (in-memory, no HTTP)");
    }
}

// 仅替代 Android 宿主，不调用 Activity 生命周期、凭据、播放器或投放 SDK。
class MainActivity extends android.app.Activity {
    boolean cmsConfigured, cmsOriginSupplied, privateMode, switchingPrivacy, foreground, layoutReady, focus, exited, reduced;
    boolean browserAvailable = true; String opened = "", lastToast = "";
    public void startActivity(android.content.Intent intent) {
        if (!browserAvailable) throw new android.content.ActivityNotFoundException();
        opened = intent.data.toString();
    }
    OnboardingScreen activeOnboarding; AppDialog appDialog; Cms.Config config, officialConfig; String configOrigin;
    final PackageManager pack = new PackageManager();
    final Map<String, SharedPreferences> stores = new HashMap<>(); final SharedPreferences prefs = memory();
    public PackageManager getPackageManager() { return pack; }
    public String getPackageName() { return pack.pkg; }
    public boolean hasWindowFocus() { return focus; }
    public boolean isFinishing() { return false; }
    public boolean isDestroyed() { return false; }
    void exitApp() { exited = true; }
    void toast(String message) { lastToast = message; }
    public SharedPreferences getSharedPreferences(String name, int mode) {
        if (!"wjys-mobile-guest-library".equals(name)) throw new AssertionError("unexpected store: " + name);
        return stores.computeIfAbsent(name, ignored -> memory());
    }
    WatchHistory.Persistence historyPersistence() {
        SharedPreferences captured = CmsLibraryScreen.localPrefs(this);
        return new WatchHistory.Persistence() {
            public String readRaw() { return captured.getString(Prefs.WATCH_HISTORY, "[]"); }
            public boolean readCorruptedPref() { return false; }
            public void writeState(String json, boolean corrupt) { captured.edit().putString(Prefs.WATCH_HISTORY, json).apply(); }
        };
    }
    static SharedPreferences memory() {
        Map<String, Object> map = new HashMap<>(); ClassLoader loader = MainActivity.class.getClassLoader();
        Object editor = Proxy.newProxyInstance(loader, new Class<?>[]{SharedPreferences.Editor.class}, (p, m, args) -> {
            if (m.getName().startsWith("put")) { map.put((String) args[0], args[1]); return p; }
            if (m.getName().equals("apply")) return null;
            throw new AssertionError(m.getName());
        });
        return (SharedPreferences) Proxy.newProxyInstance(loader, new Class<?>[]{SharedPreferences.class}, (p, m, args) -> {
            switch (m.getName()) {
                case "edit": return editor;
                case "contains": return map.containsKey(args[0]);
                case "getString": case "getBoolean": return map.getOrDefault(args[0], args[1]);
                default: throw new AssertionError(m.getName());
            }
        });
    }
}

class AppDialog implements DialogInterface {
    MainActivity a; String title, message, positiveLabel; boolean cancelable;
    OnClickListener negative, positive; OnCancelListener onCancel;
    AppDialog(MainActivity a) { this.a = a; }
    void setCancelable(boolean enabled) { cancelable = enabled; }
    void setCanceledOnTouchOutside(boolean enabled) { }
    void show() { a.appDialog = this; }
    final Button browser = new Button();
    Button getButton(int which) {
        if (which != DialogInterface.BUTTON_POSITIVE || positiveLabel == null) throw new AssertionError("unexpected button");
        return browser;
    }
    public void cancel() { if (cancelable) { onCancel.onCancel(this); dismiss(); } }
    public void dismiss() { a.appDialog = null; }
    static class Builder {
        final AppDialog d; Builder(MainActivity a) { d = new AppDialog(a); }
        Builder setTitle(String s) { d.title = s; return this; }
        Builder setMessage(String s) { d.message = s; return this; }
        Builder setNegativeButton(String s, OnClickListener f) { d.negative = f; return this; }
        Builder setPositiveButton(String s, OnClickListener f) { d.positiveLabel = s; d.positive = f; return this; }
        Builder setOnCancelListener(OnCancelListener f) { d.onCancel = f; return this; }
        AppDialog create() { return d; }
    }
}
