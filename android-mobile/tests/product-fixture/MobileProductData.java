package com.pilipala.wjcms;

import java.lang.reflect.Field;
import java.util.Collections;
import org.json.JSONObject;

/** 本机 UI 测试的已解码启动快照；保留正式 DTO 与 URL 校验，所有 HTTP 请求均报错 */
public final class MobileProductData {
    /** 构造共享层 HTTP 错误，验证手机端不会重试业务拒绝 */
    public static Exception httpFailure(int status) {
        return new CmsAccountClient.Failure(false, status >= 400 && status < 500 && status != 429, status);
    }

    /** 用真实 HTTP 处理分支验证启动和配置下载都保留状态码，不访问外网 */
    public static boolean httpStatusPreserved(int status) throws Exception {
        CmsAccountClient client = new CmsAccountClient(ORIGIN, url -> new javax.net.ssl.HttpsURLConnection(url) {
            public int getResponseCode() { return status; }
            public void disconnect() {}
            public boolean usingProxy() { return false; }
            public void connect() {}
            public String getCipherSuite() { return "fixture"; }
            public java.security.cert.Certificate[] getLocalCertificates() { return null; }
            public java.security.cert.Certificate[] getServerCertificates() { return null; }
        }, null, null);
        try {
            new CmsAppServices(client, "android-mobile", 116).initialization();
            return false;
        } catch (CmsAccountClient.Failure expected) {
            if (expected.status != status) return false;
        }
        try {
            client.fetchPublishedConfig(CONFIG);
            return false;
        } catch (CmsAccountClient.Failure expected) {
            return expected.status == status && expected.rejected == (status >= 400 && status < 500 && status != 429);
        }
    }
    public static final String ORIGIN = "https://video.example.invalid";
    public static final String CONFIG = ORIGIN + "/api/public/products/wjys/cinema/tvbox/official/android-mobile/config";
    public static final String VOD = ORIGIN + "/api/public/products/wjys/cinema/tvbox/vod";

    public static CmsAppServices.Init info(boolean update, boolean force, String download) throws Exception {
        JSONObject v = new JSONObject().put("hasUpdate", update).put("versionCode", 2)
                .put("isForce", true).put("versionName", "2").put("browserDownloadUrl", download);
        JSONObject n = new JSONObject().put("id", "1").put("title", "本地公告").put("content", "公告正文")
                .put("isForce", force).put("isTop", true);
        return new CmsAppServices.Init(Collections.emptyList(), new CmsAppServices.Version(v, 1, ORIGIN),
                CONFIG, Collections.singletonList(new CmsNoticeClient.Notice(n)));
    }

    public static CmsAppServices services(String platform) throws Exception {
        CmsAppServices services = new CmsAppServices(new CmsAccountClient(ORIGIN, url -> {
            throw new AssertionError("UI 夹具不允许 HTTP");
        }, null, null), platform, 1);
        Field cached = CmsAppServices.class.getDeclaredField("cachedInit");
        cached.setAccessible(true);
        cached.set(services, info(false, false, ""));
        return services;
    }

    public static boolean startupFailureReported() throws Exception {
        java.io.IOException failure = new java.io.IOException("fixture unavailable");
        java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicBoolean matched = new java.util.concurrent.atomic.AtomicBoolean();
        CmsAppServices services = new CmsAppServices(new CmsAccountClient(ORIGIN, url -> {
            throw failure;
        }, null, null), "android-mobile", 1);
        services.initializeInBackground(null, null, error -> {
            matched.set(error == failure);
            done.countDown();
        });
        boolean reported = done.await(5, java.util.concurrent.TimeUnit.SECONDS) && matched.get();
        Field executor = CmsAppServices.class.getDeclaredField("STARTUP");
        executor.setAccessible(true);
        ((java.util.concurrent.ExecutorService) executor.get(null)).shutdownNow();
        return reported;
    }
}
