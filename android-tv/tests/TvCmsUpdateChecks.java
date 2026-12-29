package com.pilipala.marcomovie;

import android.content.Context;
import android.content.pm.PackageInfo;
import com.pilipala.wjcms.CmsAppServices.Version;
import java.io.*;
import java.net.*;
import java.nio.file.Files;
import java.util.concurrent.TimeUnit;

/** 使用本地字节流和模拟包信息验证 TV 更新决策，测试不会连接网络或生成安装包。 */
public class TvCmsUpdateChecks {
    static final String APK = "https://updates.example.test/app.apk";
    static int checks, requests, status = 200;
    static byte[] payload = {'a', 'b', 'c'};
    static String range;
    static boolean foreignRequest;

    static void check(boolean pass, String reason) {
        checks++;
        if (!pass) throw new AssertionError(reason);
    }

    static void waitForWorker(UpdateManager manager) throws Exception {
        manager.worker.submit(() -> {}).get(5, TimeUnit.SECONDS);
        check(!manager.busy, "任务结束后必须能重试");
    }

    static void reject(Context ctx, UpdateManager manager, String reason) throws Exception {
        try {
            UpdateManager.verifyApk(ctx, manager.apk(), manager.available);
            throw new AssertionError(reason);
        } catch (IOException expected) {
            checks++;
        }
    }

    public static void main(String[] args) throws Exception {
        URL.setURLStreamHandlerFactory(protocol -> new URLStreamHandler() {
            protected URLConnection openConnection(URL url) {
                requests++;
                if (!url.toString().equals(APK)) foreignRequest = true;
                return new HttpURLConnection(url) {
                    public int getResponseCode() {
                        range = getRequestProperty("Range");
                        check(!getInstanceFollowRedirects(), "禁止自动跳转");
                        return status;
                    }
                    public String getHeaderField(String key) {
                        if ("Location".equals(key)) return "https://other.example.test/foreign";
                        if ("Content-Range".equals(key)) return "bytes 1-2/3";
                        return null;
                    }
                    public int getContentLength() { return payload.length; }
                    public InputStream getInputStream() { return new ByteArrayInputStream(payload); }
                    public void disconnect() {}
                    public void connect() {}
                    public boolean usingProxy() { return false; }
                };
            }
        });
        Context ctx = new Context();
        UpdateManager m = UpdateManager.get(ctx);
        try {
            Version old = new Version();
            old.browserDownload = APK;
            m.startupVersion(old);
            check(m.available == null && APK.equals(m.cmsDownload), "旧记录只走浏览器");
            check(!m.consumeNotice(), "未开启提醒时保持静默");
            old.noticeUpdate = true;
            m.setMode("off");
            check(!m.consumeNotice(), "仅手动检查时不弹普通提醒");
            m.setMode("notify");
            check(m.consumeNotice() && !m.consumeNotice(), "同一新版只提示一次");
            m.automatic();
            check(!m.busy && m.cmsVersion == old, "复用启动版本，避免重复请求");

            Version manual = new Version();
            manual.code = 132;
            manual.noticeUpdate = true;
            CmsAccountScreen.api.next = manual;
            m.check(true);
            waitForWorker(m);
            check(m.cmsVersion == manual && !m.consumeNotice(), "手动检查后不再弹普通提醒");
            Version forced = new Version();
            forced.required = true;
            forced.downloadUrl = forced.browserDownload = APK;
            CmsAccountScreen.api.next = forced;
            m.check(false);
            waitForWorker(m);
            check(m.cmsVersion.required && !m.consumeNotice(), "自动检查返回强更，独立于普通提醒");
            m.setMode("off");
            m.startupVersion(forced);
            check(m.cmsVersion.required && m.cmsDownload.isEmpty() && m.available.downloads.length == 1
                    && APK.equals(m.available.url), "强更优先且只使用选中的安装包");
            check(requests == 0, "未确认前不下载");

            status = 302;
            m.download();
            waitForWorker(m);
            check(requests > 0 && !foreignRequest && !m.ready(), "拒绝离站跳转");
            status = 200;
            // 在下载器取得响应后、校验前取消，不能触发安装。
            m.listen(() -> {
                if (m.busy && m.percent == 100 && !m.cancelled()) m.cancel();
            });
            m.download();
            waitForWorker(m);
            check(m.cancelled() && !m.ready() && !new File(m.folder(), "release.part").exists(),
                    "取消必须停止安装并清理临时文件");
            m.listen(null);
            payload = new byte[] {'x', 'y', 'z'};
            m.download();
            waitForWorker(m);
            check(!m.ready() && !m.apk().exists(), "摘要错误不能安装");
            Files.write(new File(m.folder(), "release.part").toPath(), new byte[] {'a'});
            status = 206;
            payload = new byte[] {'b', 'c'};
            m.download();
            waitForWorker(m);
            check(m.ready() && "bytes=1-".equals(range), "从相同摘要的断点继续并验证");
            PackageInfo next = ctx.pm.next;
            next.versionCode++;
            reject(ctx, m, "错误版本号");
            next.versionCode--;
            next.packageName = "mismatch";
            reject(ctx, m, "错误包名");
            next.packageName = ctx.getPackageName();
            next.signatures[0].value = "mismatch";
            reject(ctx, m, "错误签名");
            next.signatures[0].value = "same";
            next.applicationInfo.edition = "mobile";
            reject(ctx, m, "手机包");
            next.applicationInfo.edition = "tv";
            next.applicationInfo.minSdkVersion = 31;
            reject(ctx, m, "系统不兼容");
            next.applicationInfo.minSdkVersion = 23;
            Files.write(m.apk().toPath(), new byte[] {'x','b','c'});
            reject(ctx, m, "下载完成后的文件变化");
            System.out.println("OK " + checks + " TV CMS update checks");
        } finally {
            m.worker.shutdownNow();
        }
    }
}
