package com.pilipala.wjcms;

import java.io.IOException;
import java.security.SecureRandom;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;

/** All operations for one origin run serially on the account worker. */
public final class CmsAccountSession {
    private static final ScheduledExecutorService WORKER = Executors.newSingleThreadScheduledExecutor();
    public interface Store {
        String read(String name);

        boolean write(String name, String value);
    }

    public static final class LogoutResult {
        public final boolean localErased;
        public final boolean serverConfirmed;

        LogoutResult(boolean localErased, boolean serverConfirmed) {
            this.localErased = localErased;
            this.serverConfirmed = serverConfirmed;
        }
    }

    private final CmsAccountClient client;
    private final Store store;
    private static final String SETUP = "tv_account_setup";
    private static final String COMPLETE = "complete";
    private volatile String refresh;
    private volatile CmsAccountClient.Profile display;
    private String generated = "";
    private String access = "";
    private long accessExpiresAt;
    private volatile CmsAccountClient.Profile profile;

    public CmsAccountSession(CmsAccountClient client, Store store, String deviceType) {
        this.client = client;
        this.store = store;
    }

    public CmsAccountClient.Profile authenticate(boolean register, String memberName, String password) throws IOException {
        return signIn(client.authenticate(register, memberName, password), "");
    }

    private CmsAccountClient.Profile signIn(CmsAccountClient.Credentials credentials, String recovery) throws IOException {
        CmsAccountClient.Profile current = client.profile(credentials.access);
        if (!current.id.equals(credentials.memberId)) throw new CmsAccountClient.Failure(false, true);
        clearPageAds();
        adopt(credentials, current, recovery);
        store.write(SETUP, COMPLETE);
        profile = current;
        return current;
    }

    /** Display only. Library ownership always requires verifiedMemberId(). */
    public CmsAccountClient.Profile displayProfile() { return display; }

    private static final String PENDING_REWARD = "tv_pending_reward";
    // 广告配置仅在当前进程内复用，冷启动时由服务端重新判断会员权益。
    private volatile JSONObject pageAds;
    private volatile long adExpiresAt;

    /** 以单调时钟检查缓存，设备修改日期不会延长免广告权益。 */
    public JSONObject cachedPageAds() {
        return System.nanoTime() / 1_000_000L < adExpiresAt ? pageAds : null;
    }

    /** 账号或权益变化后使页面广告配置立即失效 */
    public void clearPageAds() {
        pageAds = null;
        adExpiresAt = 0;
    }

    JSONObject pageAdConfig() throws IOException {
        JSONObject config = cachedPageAds();
        return config == null ? refreshPageAds() : config;
    }

    /** 服务端给出的有效期同时约束五分钟缓存与会员截止时间。 */
    private JSONObject refreshPageAds() throws IOException {
        long started = System.nanoTime() / 1_000_000L;
        JSONObject config = adConfig();
        long remaining = Math.max(0, Math.min(300_000L, config.optLong("cacheMilliseconds", 300_000L)));
        adExpiresAt = started + remaining;
        pageAds = config;
        return config;
    }

    public JSONObject adConfig() throws IOException {
        String path = CmsAccountClient.ROOT + "app/ad/config?platform=android-tv&switches=true";
        return hasSession() ? authorized(token -> client.request("GET", path, token, null, false))
                : client.request("GET", path, null, null, false);
    }

    /** 广告会话操作复用账号队列与续期，登录凭证只发往当前 CMS。 */
    public JSONObject rewardRequest(String method, String action, JSONObject body) throws IOException {
        return authorized(token -> client.request(method, CmsAccountClient.ROOT + "member/rewarded-video/" + action, token, body, false));
    }

    /** 正式直看与联调预览共用验奖接口，只有服务端到账才返回奖励分钟数 */
    public int confirmApex(String requestId, String transaction) throws IOException {
        JSONObject body = CmsAccountClient.fields("requestId", requestId, "transId", transaction);
        JSONObject result = rewardRequest("POST", "apex/confirm", body);
        return "completed".equals(result.optString("status")) ? result.optInt("rewardMinutes") : 0;
    }

    /** 在账号队列异步确认原交易，广告页销毁不影响验奖和资料刷新 */
    public void confirmPlaybackReward(String owner, String requestId, String transaction, long expiresAt) {
        enqueue(new Runnable() {
            private int retries;

            /** 延迟重试时重新核对账号，避免切换账号后提交上一位用户的交易 */
            @Override public void run() {
                if (display == null || !display.id.equals(owner) || System.currentTimeMillis() >= expiresAt) return;
                try {
                    // 首次提交前加密记录交易，进程中断后可在原有效期内补交。
                    if (retries == 0) {
                        store.write(PENDING_REWARD, CmsAccountClient.fields("owner", owner, "requestId", requestId,
                                "transId", transaction, "expiresAt", Long.toString(expiresAt)).toString());
                    }
                    if (confirmApex(requestId, transaction) > 0) {
                        // 前一笔的延迟回执不能清掉后续分集的新交易。
                        JSONObject saved = pendingReward();
                        if (saved != null && requestId.equals(saved.optString("requestId"))) store.write(PENDING_REWARD, "");
                        rewardGranted();
                        return;
                    }
                } catch (IOException unavailable) {
                    // 网络中断与厂商通知晚到都沿用原交易补查，不再触发播放或扣次。
                }
                if (retries++ < 2) WORKER.schedule(this, 1200, TimeUnit.MILLISECONDS);
            }
        });
    }

    /** 仅允许原账号在会话有效期内继续验奖，跨进程重启仍可恢复。 */
    private JSONObject pendingReward() {
        if (display == null) return null;
        String saved = store.read(PENDING_REWARD);
        if (saved == null || saved.isEmpty()) return null;
        try {
            JSONObject record = new JSONObject(saved);
            if (record.optLong("expiresAt") > System.currentTimeMillis()) {
                return display.id.equals(record.optString("owner")) ? record : null;
            }
        } catch (org.json.JSONException invalid) {
            // 旧记录损坏时按正常播放流程重新检查账号权益。
        }
        store.write(PENDING_REWARD, "");
        return null;
    }

    /** 到账后立即重读会员资料并清除旧广告权益。 */
    public void rewardGranted() {
        clearPageAds();
        try { loadProfile(); }
        catch (IOException unavailable) { /* 服务端已确认到账，资料刷新失败不阻止当前播放；下次读取重试。 */ }
    }

    /** 从同一条加密记录恢复凭据，旧版本只有刷新令牌时沿用原续期流程 */
    public synchronized boolean hasSession() {
        if (refresh == null) {
            String stored = store.read("refresh");
            // Earlier versions stored just the raw refresh token.
            if (stored != null && stored.startsWith("{")) {
                try {
                    JSONObject saved = new JSONObject(stored);
                    stored = saved.getString("refresh");
                    if (CmsAccountClient.validToken(stored)) {
                        display = new CmsAccountClient.Profile(saved);
                        generated = saved.optString("generated", "");
                        // 仅复用未到期的短期令牌，服务端仍可提前撤销。
                        accessExpiresAt = saved.optLong("accessExpiresAt");
                        String cached = saved.optString("access");
                        if (accessExpiresAt > System.currentTimeMillis() && CmsAccountClient.validToken(cached)) {
                            access = cached;
                        }
                    }
                } catch (org.json.JSONException | IOException invalid) {
                    stored = "";
                }
            }
            refresh = CmsAccountClient.validToken(stored) ? stored : "";
        }
        return !refresh.isEmpty();
    }

    public static void enqueue(Runnable work) {
        WORKER.execute(work);
    }

    /** 启动时恢复账号，短暂断网后在同一账号队列重试，不阻塞播放检查 */
    public void start(boolean privateMode) {
        start(privateMode, null);
    }

    /** 账号恢复后为标准版刷新广告配置，成功后在账号队列通知启动页面 */
    public void start(boolean privateMode, Runnable onPageAdsReady) {
        if (privateMode) return;
        enqueue(new Runnable() {
            private int retries;
            private boolean adsRequested;

            /** 复用首次注册记录，播放或手动登录已恢复账号时跳过延迟任务 */
            @Override public void run() {
                if (retries > 0 && profile != null) return;
                boolean retry;
                try {
                    // 已有有效凭据时直接请求在线广告权益，会员资料在通知页面后继续后台刷新。
                    if (!adsRequested && onPageAdsReady != null && hasSession() && accessUsable()) {
                        adsRequested = true;
                        refreshPageAds();
                        onPageAdsReady.run();
                    }
                    // 有本地会话但资料未取到也需重试，主动退出后无会话则保持退出。
                    retry = restoreOrRegister() == null && hasSession();
                } catch (CmsAccountClient.Failure failure) {
                    // 凭证被明确拒绝时不重复登录，也不注册替代账号。
                    if (failure.expired || failure.rejected || failure.httpStatus == 403) return;
                    retry = true;
                } catch (IOException unavailable) {
                    retry = true;
                }
                if (retry) {
                    // 延迟一秒、两秒各重试一次，期间用户点播放可先执行恢复。
                    if (retries < 2) WORKER.schedule(this, ++retries, TimeUnit.SECONDS);
                    return;
                }
                // 重启后仅恢复未完成的会员验奖，不恢复上个进程的播放任务。
                JSONObject pending = pendingReward();
                if (pending != null) {
                    confirmPlaybackReward(pending.optString("owner"), pending.optString("requestId"),
                            pending.optString("transId"), pending.optLong("expiresAt"));
                }
                // 兼容版不请求启动广告。配置失败时不以游客身份重试，后续页面按需拉取。
                if (!adsRequested && onPageAdsReady != null) {
                    try {
                        refreshPageAds();
                        onPageAdsReady.run();
                    } catch (IOException unavailable) {
                        clearPageAds();
                    }
                }
            }
        });
    }

    /** Account worker only. A lost registration response must not create another member. */
    public CmsAccountClient.Profile restoreOrRegister() throws IOException {
        if (hasSession()) {
            // Includes sessions saved by earlier TV versions. Never replace an existing account.
            if (!COMPLETE.equals(store.read(SETUP))) store.write(SETUP, COMPLETE);
            return loadProfile();
        }
        String pending = store.read(SETUP);
        if (COMPLETE.equals(pending)) return null;
        if (pending == null || pending.isEmpty()) {
            SecureRandom random = new SecureRandom();
            String alphabet = "abcdefghijklmnopqrstuvwxyz0123456789";
            StringBuilder name = new StringBuilder("tv");
            while (name.length() < 12) name.append(alphabet.charAt(random.nextInt(alphabet.length())));
            String password = new java.math.BigInteger(256, random).setBit(256).toString(16).substring(1);
            // The origin-scoped store encrypts this single value before the first request.
            if (!store.write(SETUP, name + ":" + password)) throw new IOException("Account storage unavailable");
            return signIn(client.authenticate(true, name.toString(), password), name + ":" + password);
        }
        if (!pending.matches("tv[a-z0-9]{10}:[0-9a-f]{64}")) throw new IOException("Invalid TV account setup");
        String name = pending.substring(0, 12);
        String password = pending.substring(13);
        CmsAccountClient.Credentials credentials;
        try {
            credentials = client.authenticate(false, name, password);
        } catch (CmsAccountClient.Failure failure) {
            if (!failure.rejected) throw failure;
            credentials = client.authenticate(true, name, password);
        }
        return signIn(credentials, pending);
    }

    public String verifiedMemberId() {
        CmsAccountClient.Profile current = profile;
        return current == null ? "" : current.id;
    }

    public CmsLibrary library() {
        return new CmsLibrary(this);
    }

    JSONObject request(String method, String path, String token, JSONObject body, boolean empty)
            throws IOException {
        return client.request(method, path, token, body, empty);
    }

    public CmsAccountClient.Profile loadProfile() throws IOException {
        if (!hasSession()) return null;
        try {
            boolean rotated = !accessUsable();
            if (rotated) renew();
            try {
                return verifiedProfile();
            } catch (CmsAccountClient.Failure failure) {
                if (!failure.expired || rotated) throw failure;
                renew();
                return verifiedProfile();
            }
        } catch (CmsAccountClient.Failure failure) {
            if (failure.expired) {
                clear();
                throw failure;
            }
            return null;
        } catch (IOException offline) {
            return null;
        }
    }

    /** 普通意见沿用 CMS 的「其他」类型。 */
    public void feedback(String content) throws IOException {
        authorized(token -> { client.feedback(token, 3, "Android TV", content); return null; });
    }

    /** 脱敏诊断使用 BUG 反馈类型，会员和租户由服务端鉴权确定。 */
    public void reportCrash(String title, String content) throws IOException {
        authorized(token -> { client.feedback(token, 1, title, content); return null; });
    }

    interface Authorized<T> {
        T run(String token) throws IOException;
    }

    <T> T authorized(Authorized<T> operation) throws IOException {
        if (!hasSession()) throw new CmsAccountClient.Failure(true, true);
        boolean refreshed = !accessUsable();
        try {
            if (refreshed) renew();
            try {
                return operation.run(access);
            } catch (CmsAccountClient.Failure failure) {
                if (refreshed || !failure.expired) throw failure;
                renew();
                return operation.run(access);
            }
        } catch (CmsAccountClient.Failure failure) {
            if (failure.expired) clear();
            throw failure;
        }
    }

    /** 服务端确认归属后更新资料，保留同一会话的有效凭据 */
    private CmsAccountClient.Profile verifiedProfile() throws IOException {
        CmsAccountClient.Profile current = client.profile(access);
        if (display != null && !current.id.equals(display.id)) throw new CmsAccountClient.Failure(true, true);
        if (display != null && (!current.groupName.equals(display.groupName)
                || (profile != null && !current.endTime.equals(profile.endTime)))) clearPageAds();
        if (display == null || !current.nickName.equals(display.nickName) || !current.groupName.equals(display.groupName)) {
            save(refresh, current, generated, access, accessExpiresAt);
        }
        display = current;
        profile = current;
        return current;
    }

    private void renew() throws IOException {
        CmsAccountClient.Credentials changed;
        try {
            changed = client.refresh(refresh);
        } catch (CmsAccountClient.Failure failure) {
            if (!failure.expired || display == null || !generated.matches("tv[a-z0-9]{10}:[0-9a-f]{64}")) throw failure;
            // A completed setup can only log in again, never register a replacement.
            try {
                changed = client.authenticate(false, generated.substring(0, 12), generated.substring(13));
            } catch (CmsAccountClient.Failure denied) {
                if (denied.rejected) throw failure;
                throw denied;
            }
        }
        if (display != null && !display.id.equals(changed.memberId)) throw new CmsAccountClient.Failure(true, true);
        if (changed.refresh.equals(refresh)) throw new CmsAccountClient.Failure(false, false);
        adopt(changed, display, generated);
    }

    /** 按服务地址一次加密保存账号与令牌，避免轮换后恢复出不同会话的凭据 */
    private boolean save(String token, CmsAccountClient.Profile owner, String recovery, String bearer, long expires) throws IOException {
        if (owner == null) return store.write("refresh", token);
        return store.write("refresh", CmsAccountClient.fields("refresh", token, "id", owner.id,
                "nick", owner.nickName, "isMember", Boolean.toString(!owner.groupName.isEmpty()),
                "access", expires > 0 ? bearer : null, "accessExpiresAt", Long.toString(expires),
                "generated", recovery).toString());
    }

    /** 仅用服务端令牌的 exp 安排本地续期，权限仍由接口判定 */
    private synchronized void adopt(CmsAccountClient.Credentials credentials, CmsAccountClient.Profile owner,
            String recovery) throws IOException {
        long expires = 0;
        // 登录接口未单独返回有效期。无法读取时只在当前进程使用，不猜测缓存时长。
        String[] parts = credentials.access.split("\\.");
        if (parts.length == 3) {
            try {
                byte[] payload = com.pilipala.source.WebdavBindCrypto.decodeBase64Url(parts[1]);
                expires = new JSONObject(new String(payload, java.nio.charset.StandardCharsets.UTF_8)).optLong("exp") * 1000L;
            } catch (IllegalArgumentException | org.json.JSONException ignored) {
                // 非 JWT 凭据沿用服务端 401 触发刷新。
            }
        }
        if (!save(credentials.refresh, owner, recovery, credentials.access, expires)) throw new IOException("Account storage unavailable");
        display = owner;
        generated = recovery;
        access = credentials.access;
        accessExpiresAt = expires;
        refresh = credentials.refresh;
    }

    public LogoutResult logout() {
        String previousRefresh = hasSession() ? refresh : "";
        String previousAccess = accessUsable() ? access : "";
        boolean setupCleared = store.write(SETUP, COMPLETE);
        boolean localErased = clear() && setupCleared;
        boolean serverConfirmed = revokeSession(previousAccess, previousRefresh);
        return new LogoutResult(localErased, serverConfirmed);
    }

    /** 已知过期时主动续期，提前失效由服务端 401 触发刷新 */
    private boolean accessUsable() {
        return !access.isEmpty() && (accessExpiresAt == 0 || System.currentTimeMillis() < accessExpiresAt);
    }

    private boolean revokeSession(String previousAccess, String previousRefresh) {
        try {
            if (!previousAccess.isEmpty()) {
                try {
                    client.logout(previousAccess, previousRefresh);
                    return true;
                } catch (CmsAccountClient.Failure failure) {
                    if (!failure.expired) return false;
                }
            }
            if (previousRefresh.isEmpty()) return false;
            // The rotated credentials are used only to revoke this session.
            CmsAccountClient.Credentials current = client.refresh(previousRefresh);
            client.logout(current.access, current.refresh);
            return true;
        } catch (IOException unavailable) {
            return false;
        }
    }

    /** 退出或会话失效时清除内存和本地加密记录 */
    private synchronized boolean clear() {
        display = null;
        generated = "";
        clearPageAds();
        refresh = "";
        access = "";
        accessExpiresAt = 0;
        profile = null;
        return eraseSavedSession();
    }

    public boolean eraseSavedSession() {
        return store.write("refresh", "");
    }
}
