package com.pilipala.wjcms;

import java.io.*;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.HttpsURLConnection;
import org.json.JSONObject;

/** 使用实际 TV 账号实现验证冷启动自动恢复、账号归属和失败后的凭据保留 */
public final class TvAutomaticAccountChecks {
    static int checks;
    static void check(boolean condition, String label) {
        if (!condition) throw new AssertionError(label);
        checks++;
    }
    static final class Store implements CmsAccountSession.Store {
        final HashMap<String,String> values = new HashMap<>();
        final CountDownLatch completed = new CountDownLatch(1);
        public String read(String name) { return values.getOrDefault(name, ""); }
        public boolean write(String name, String value) {
            values.put(name,value);
            if ("complete".equals(value)) completed.countDown();
            return true;
        }
    }
    static final class Gateway implements CmsAccountClient.ConnectionFactory {
        int refreshStatus = 403, historyStatus = 200, registrations, logins, sequence, adRequests;
        int loginStatus = 200, lostRegistration, lostProfile, lostRefresh, refreshes;
        int requests, transientFailures, status = 200, readTimeout, firstConnect, lastConnect;
        String message = "RefreshToken 无效或已过期", registeredBody, owner = "42";
        String access = "access";
        boolean malformed;
        public HttpsURLConnection open(URL url) {
            return new HttpsURLConnection(url) {
                final String path = url.getPath();
                final ByteArrayOutputStream sent = new ByteArrayOutputStream();
                public OutputStream getOutputStream() { return sent; }
                public int getResponseCode() throws IOException {
                    requests++;
                    if (requests == 1) firstConnect = getConnectTimeout();
                    lastConnect = getConnectTimeout();
                    readTimeout = getReadTimeout();
                    if (transientFailures > 0) { transientFailures--; throw new java.net.SocketTimeoutException(); }
                    if (status != 200) return status;
                    if (path.endsWith("/refresh-token")) {
                        refreshes++;
                        if (lostRefresh > 0) { lostRefresh--; throw new java.net.SocketTimeoutException(); }
                        if (refreshStatus == 0) throw new java.net.SocketTimeoutException();
                        return refreshStatus;
                    }
                    if (path.endsWith("/history/list")) return historyStatus;
                    if (path.endsWith("/register")) {
                        if (registrations > 0) check(sent.toString().equals(registeredBody), "补注册必须使用同一账号");
                        registrations++;
                        registeredBody = sent.toString();
                    }
                    if (path.endsWith("/login")) {
                        logins++;
                        check(sent.toString().equals(registeredBody), "自动恢复仅使用原账号凭据");
                        return loginStatus;
                    }
                    return 200;
                }
                public InputStream getErrorStream() {
                    String body = malformed ? "<html>Forbidden</html>"
                            : new JSONObject().put("error", new JSONObject().put("message", message)).toString();
                    return new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8));
                }
                /** 模拟启动恢复和广告配置响应，验证两次请求绑定同一账号 */
                public InputStream getInputStream() throws IOException {
                    if (path.endsWith("/register") && lostRegistration > 0) {
                        lostRegistration--;
                        throw new java.net.SocketTimeoutException();
                    }
                    if (path.endsWith("/info") && lostProfile > 0) {
                        lostProfile--;
                        throw new java.net.SocketTimeoutException();
                    }
                    JSONObject body;
                    if (path.endsWith("/info")) body = new JSONObject().put("id",owner).put("nick","测试账号");
                    else if (path.endsWith("/ad/config")) {
                        adRequests++;
                        body = new JSONObject().put("adsEnabled", false).put("cacheMilliseconds", 300000)
                                .put("authenticated", ("Bearer " + access).equals(getRequestProperty("Authorization")));
                    } else if (path.endsWith("/history/list")) {
                        check("Bearer access".equals(getRequestProperty("Authorization")), "历史请求使用恢复后的登录状态");
                        body = new JSONObject().put("items",new org.json.JSONArray()).put("totalCount",0);
                    } else body = new JSONObject().put("token",access).put("refreshToken","refresh."+(++sequence)).put("memberId",owner);
                    return new ByteArrayInputStream(body.toString().getBytes(StandardCharsets.UTF_8));
                }
                public void connect() {}
                public void disconnect() {}
                public boolean usingProxy() { return false; }
                public String getCipherSuite() { return null; }
                public java.security.cert.Certificate[] getLocalCertificates() { return null; }
                public java.security.cert.Certificate[] getServerCertificates() { return null; }
            };
        }
    }
    /** 验证播放前只读请求的超时和重试范围，业务拒绝及写入不得重发 */
    private static void checkPlaybackRequests() throws IOException {
        Gateway gateway = new Gateway();
        CmsAccountClient client = new CmsAccountClient("https://account.invalid",gateway,null,null);
        String quota = CmsAccountClient.ROOT + "member/rewarded-video/quota";
        for (String path : new String[] {CmsAccountClient.ROOT + "app/ad/config?platform=android-tv&switches=true",quota}) {
            gateway.transientFailures = 1;
            gateway.requests = 0;
            client.request("GET",path,null,null,false);
            check(gateway.requests == 2 && gateway.readTimeout == 15000, "短暂断网重试一次并使用广告读取时限");
            check(gateway.firstConnect == 5000 && gateway.lastConnect == 10000, "仅超时后的只读重试延长连接时限");
        }
        for (int status : new int[] {401,403,404,429,503}) {
            gateway.status = status;
            gateway.requests = 0;
            try { client.request("GET",quota,null,null,false); throw new AssertionError("错误状态被忽略"); }
            catch (CmsAccountClient.Failure expected) {
                check(expected.httpStatus == status && gateway.requests == (status == 503 ? 2 : 1), "只重试服务故障");
            }
        }
        gateway.status = 200;
        gateway.transientFailures = 5;
        gateway.requests = 0;
        try { client.request("GET",quota,null,null,false); throw new AssertionError("持续超时未返回失败"); }
        catch (java.net.SocketTimeoutException expected) { check(gateway.requests == 2, "重试总次数受限"); }
        gateway.requests = 0;
        try {
            client.request("POST",CmsAccountClient.ROOT+"member/rewarded-video/sessions/test/skip",null,new JSONObject(),false);
            throw new AssertionError("写入超时未返回失败");
        } catch (java.net.SocketTimeoutException expected) { check(gateway.requests == 1, "扣次请求不自动重发"); }
    }

    /** 走真实启动队列，模拟首次注册和资料请求丢失、已登录账号续期超时与主动退出 */
    private static void checkStartup() throws Exception {
        // 以带有效期的模拟响应走实际保存、冷启动和广告请求，验证资料更新不挡开屏。
        Gateway fast = new Gateway();
        String payload = new JSONObject().put("exp", System.currentTimeMillis()/1000+600).toString();
        fast.access = "test." + java.util.Base64.getUrlEncoder().withoutPadding()
                .encodeToString(payload.getBytes(StandardCharsets.UTF_8)) + ".test";
        Store local = new Store();
        CmsAccountClient api = new CmsAccountClient("https://account.invalid",fast,null,null);
        new CmsAccountSession(api,local,"android-tv").restoreOrRegister();
        CmsAccountSession hot = new CmsAccountSession(api,local,"android-tv");
        CountDownLatch early = new CountDownLatch(1);
        hot.start(false, () -> {
            if (hot.verifiedMemberId().isEmpty() && hot.cachedPageAds().optBoolean("authenticated")) early.countDown();
        });
        check(early.await(2,TimeUnit.SECONDS) && fast.refreshes == 0, "有效令牌先取在线配置，不等待资料或续期");

        Gateway lost = new Gateway();
        lost.lostRegistration = 1;
        CmsAccountSession fresh = new CmsAccountSession(
                new CmsAccountClient("https://account.invalid",lost,null,null),new Store(),"android-tv");
        fresh.start(false);

        // 注册未送达时，登录明确提示账号不存在才能用原信息补注册。
        Gateway missing = new Gateway();
        missing.lostRegistration = 1;
        missing.loginStatus = 403;
        missing.message = "用户名或密码错误";
        CmsAccountSession pending = new CmsAccountSession(
                new CmsAccountClient("https://account.invalid",missing,null,null),new Store(),"android-tv");
        pending.start(false);

        Gateway denied = new Gateway();
        denied.lostRegistration = 1;
        denied.loginStatus = 403;
        denied.message = "会员账号不可用";
        new CmsAccountSession(new CmsAccountClient("https://account.invalid",denied,null,null),new Store(),"android-tv").start(false);

        Gateway cached = new Gateway();
        cached.refreshStatus = 200;
        cached.lostRefresh = 1;
        Store saved = new Store();
        CmsAccountClient client = new CmsAccountClient("https://account.invalid",cached,null,null);
        new CmsAccountSession(client,saved,"android-tv").restoreOrRegister();
        CmsAccountSession returning = new CmsAccountSession(client,saved,"android-tv");
        // 模拟旧版本留下的可投放配置，冷启动必须以联网返回的免广告结果为准。
        saved.write("tv_page_ads", new JSONObject().put("adsEnabled", true).toString());
        CountDownLatch adsReady = new CountDownLatch(1);
        returning.start(false, adsReady::countDown);

        Store exited = new Store();
        exited.write("tv_account_setup","complete");
        new CmsAccountSession(client,exited,"android-tv").start(false);
        new CmsAccountSession(client,new Store(),"android-tv").start(true);

        // 最后一个任务在第二次重试后验证成功，用它作为信号，避免按固定时长猜测结果。
        Gateway delay = new Gateway();
        delay.lostProfile = 2;
        Store waiting = new Store();
        CmsAccountSession retry = new CmsAccountSession(
                new CmsAccountClient("https://account.invalid",delay,null,null),waiting,"android-tv");
        retry.start(false);
        check(waiting.completed.await(8,TimeUnit.SECONDS), "启动两次重试后仍未恢复");
        CountDownLatch drained = new CountDownLatch(1);
        CmsAccountSession.enqueue(drained::countDown);
        check(drained.await(2,TimeUnit.SECONDS), "账号队列未完成");
        check("42".equals(hot.verifiedMemberId()), "命中令牌后后台刷新资料");
        // 缓存失效走正常轮换，退出后下一进程没有可复用的凭据。
        local.write("refresh",new JSONObject(local.read("refresh")).put("accessExpiresAt",1).toString());
        fast.refreshStatus = 200;
        CmsAccountSession expired = new CmsAccountSession(api,local,"android-tv");
        check(expired.loadProfile() != null && fast.refreshes == 1, "过期令牌仅刷新一次");
        check(expired.logout().localErased && !new CmsAccountSession(api,local,"android-tv").hasSession(), "退出清除加密会话");
        check("42".equals(fresh.verifiedMemberId()) && lost.registrations == 1 && lost.logins == 1, "注册回包丢失后登录原账号");
        check("42".equals(pending.verifiedMemberId()) && missing.registrations == 2, "补发未送达的注册请求");
        check(denied.registrations == 1 && denied.logins == 1, "非凭证错误不补注册");
        check("42".equals(returning.verifiedMemberId()) && cached.refreshes == 2, "续期超时自动重试");
        check(adsReady.getCount() == 0 && returning.cachedPageAds() != null, "冷启动配置就绪后通知广告组件");
        JSONObject config = returning.pageAdConfig();
        check(config.getBoolean("authenticated") && !config.getBoolean("adsEnabled"), "按恢复后的账号获取免广告开关");
        check(cached.adRequests == 1 && config == returning.cachedPageAds(), "开屏和首页共用同一份在线配置");
        check(cached.registrations == 1 && cached.logins == 0, "主动退出和隐私空间不触发注册或登录");
        check("42".equals(retry.verifiedMemberId()) && delay.registrations == 1 && delay.logins == 2, "两次资料中断只恢复原账号");
    }

    /** 验证账号恢复和授权边界，结束后退出独立测试进程中的常驻账号队列 */
    public static void main(String[] args) throws Exception {
        Gateway gateway = new Gateway();
        Store store = new Store();
        CmsAccountClient client = new CmsAccountClient("https://account.invalid",gateway,null,null);
        check("42".equals(new CmsAccountSession(client,store,"android-tv").restoreOrRegister().id), "首次启动自动建立账号");
        for (String message : new String[]{"RefreshToken 无效或已过期","刷新令牌已使用、撤销或过期"}) {
            gateway.message = message;
            int before = gateway.logins;
            CmsAccountSession cold = new CmsAccountSession(client,store,"android-tv");
            check("42".equals(cold.restoreOrRegister().id), "冷启动凭证失效后自动恢复同一账号");
            check("42".equals(cold.verifiedMemberId()), "登录成功由服务端资料确认");
            cold.library().list(true,0);
            check(gateway.logins == before+1 && gateway.registrations == 1, "只重登一次且不注册替代账号");
        }
        for (int status : new int[]{0,403,503}) {
            gateway.refreshStatus=status;
            gateway.message="会员账号不可用";
            String saved=store.read("refresh");
            int before=gateway.logins;
            CmsAccountSession cold=new CmsAccountSession(client,store,"android-tv");
            check(cold.restoreOrRegister()==null, "权限拒绝或服务故障不伪造成功");
            check(saved.equals(store.read("refresh")) && before==gateway.logins, "保留账号且不绕过权限拒绝");
        }
        gateway.refreshStatus=403;
        gateway.malformed=true;
        String saved=store.read("refresh");
        check(new CmsAccountSession(client,store,"android-tv").restoreOrRegister()==null && saved.equals(store.read("refresh")), "非约定响应保留账号");
        gateway.malformed=false;
        gateway.message="RefreshToken 无效或已过期";
        CmsAccountSession restored = new CmsAccountSession(client,store,"android-tv");
        check("42".equals(restored.restoreOrRegister().id), "服务恢复后下次启动继续自动登录");
        gateway.historyStatus=403;
        int logins=gateway.logins;
        try { restored.library().list(true,0); throw new AssertionError("历史权限拒绝被忽略"); }
        catch (CmsAccountClient.Failure denied) {
            check(!denied.expired && restored.hasSession() && gateway.logins==logins, "业务接口403不触发登录恢复");
        }
        check(gateway.registrations==1,"全部启动沿用唯一账号");
        checkPlaybackRequests();
        try { checkStartup(); }
        catch (Exception | AssertionError failure) { failure.printStackTrace(); System.exit(1); }
        System.out.println("PASS TV automatic account recovery ("+checks+" checks)");
        System.exit(0);
    }
}
