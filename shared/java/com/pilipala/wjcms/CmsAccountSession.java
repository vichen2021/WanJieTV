package com.pilipala.wjcms;

import java.io.IOException;
import java.security.SecureRandom;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONException;
import org.json.JSONObject;

/** All operations for one origin run serially on the account worker. */
public final class CmsAccountSession {
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();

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
    private final String deviceType;
    private final boolean automaticRegistration;
    private final String setupKey;
    private static final String COMPLETE = "complete";
    private String refresh;
    private String access = "";
    private String device = "";
    private String memberId = "";
    private String generated = "";
    private volatile String accountName = "";
    private volatile String displayName = "";
    private volatile CmsAccountClient.Profile profile;
    private boolean installationRegistered;

    public CmsAccountSession(CmsAccountClient client, Store store, String deviceType) {
        this(client, store, deviceType, false);
    }

    /** 自动创建账号由发行端显式启用，既有调用方继续沿用原登录行为 */
    public CmsAccountSession(CmsAccountClient client, Store store, String deviceType,
            boolean automaticRegistration) {
        this.client = client;
        this.store = store;
        this.deviceType = deviceType;
        this.automaticRegistration = automaticRegistration;
        this.setupKey = deviceType + "_account_setup";
    }

    /** 登录或注册后先从网关核对会员归属，再替换本机的旧会话 */
    public CmsAccountClient.Profile authenticate(
            boolean register, String username, String password, String nickname)
            throws IOException {
        CmsAccountClient.Credentials credentials =
                client.authenticate(
                        register, username, password, nickname, installId(), deviceType);
        return acceptCredentials(credentials, username, "");
    }

    /** 核对服务端会员归属后一起保存会话与本机自动账号的恢复凭据 */
    private CmsAccountClient.Profile acceptCredentials(CmsAccountClient.Credentials credentials,
            String username, String recovery) throws IOException {
        CmsAccountClient.Profile current = client.profile(credentials.access);
        if (!credentials.memberId.equals(current.id))
            throw new CmsAccountClient.Failure(false, true);
        memberId = current.id;
        accountName = username;
        generated = recovery;
        displayName = current.nickName;
        adopt(credentials);
        profile = current;
        // 有效会话与恢复凭据已一起加密落盘，待注册记录不再保留第二份密码。
        if (automaticRegistration) store.write(setupKey, COMPLETE);
        return current;
    }

    /** 同一加密记录保存刷新凭证与已验证的会员编号；旧网关的裸凭证不跨产品迁移 */
    public boolean hasSession() {
        if (refresh == null) {
            String stored = store.read("refresh");
            refresh = "";
            if (stored != null && !stored.isEmpty()) {
                try {
                    JSONObject saved = new JSONObject(stored);
                    String token = saved.optString("refreshToken");
                    String owner = saved.optString("memberId");
                    if (CmsAccountClient.validToken(token) && !owner.isEmpty()) {
                        refresh = token;
                        memberId = owner;
                        displayName = saved.optString("displayName");
                        accountName = saved.optString("accountName");
                        String recovery = saved.optString("generated");
                        generated = automaticRegistration && recovery.matches("xh[a-z0-9]{10}:[0-9a-f]{64}")
                                ? recovery : "";
                    }
                } catch (JSONException legacy) {
                    // 旧产品没有记录账号归属，要求重新登录，不发送旧令牌。
                    eraseSavedSession();
                }
            }
        }
        return !refresh.isEmpty();
    }

    public static void enqueue(Runnable work) {
        WORKER.execute(work);
    }

    /** 隐私模式不发起账号请求，其余按发行端选择恢复或首次注册 */
    public void start(boolean privateMode) {
        if (privateMode) return;
        enqueue(
                new Runnable() {
                    @Override
                    public void run() {
                        try {
                            if (automaticRegistration) restoreOrRegister();
                            else if (hasSession()) loadProfile();
                            else registerGuest();
                        } catch (IOException unavailable) {
                            // Interactive account actions remain available for retry.
                        }
                    }
                });
    }

    /** 账号队列中恢复原会话；注册响应丢失时使用已加密保存的同一账号恢复 */
    public CmsAccountClient.Profile restoreOrRegister() throws IOException {
        if (hasSession()) {
            if (automaticRegistration) store.write(setupKey, COMPLETE);
            return loadProfile();
        }
        if (!automaticRegistration) return null;
        String pending = store.read(setupKey);
        if (COMPLETE.equals(pending)) return null;
        if (pending == null || pending.isEmpty()) {
            SecureRandom random = new SecureRandom();
            String alphabet = "abcdefghijklmnopqrstuvwxyz0123456789";
            StringBuilder name = new StringBuilder("xh");
            while (name.length() < 12) name.append(alphabet.charAt(random.nextInt(alphabet.length())));
            byte[] entropy = new byte[32];
            random.nextBytes(entropy);
            StringBuilder password = new StringBuilder(64);
            for (byte value : entropy) {
                password.append(Character.forDigit((value & 0xff) >>> 4, 16));
                password.append(Character.forDigit(value & 15, 16));
            }
            // 首次请求前先落盘，断网或进程退出都不会生成第二个账号。
            if (!store.write(setupKey, name + ":" + password))
                throw new IOException("Account storage unavailable");
            return acceptCredentials(client.authenticate(true, name.toString(), password.toString(), "",
                    installId(), deviceType), name.toString(), name + ":" + password);
        }
        if (!pending.matches("xh[a-z0-9]{10}:[0-9a-f]{64}"))
            throw new IOException("Invalid account setup");
        String name = pending.substring(0, 12), password = pending.substring(13);
        // 优先登录已创建的账号；网络或服务故障时保留原记录，不发起重复注册。
        CmsAccountClient.Credentials credentials;
        try {
            credentials = client.authenticate(false, name, password, "", installId(), deviceType);
        } catch (CmsAccountClient.Failure failure) {
            if (!failure.rejected || failure.status != 400 && failure.status != 401) throw failure;
            credentials = client.authenticate(true, name, password, "", installId(), deviceType);
        }
        return acceptCredentials(credentials, name, pending);
    }

    /** 仅供账号页展示用户名，不参与授权 */
    public String accountName() { return accountName; }

    /** 自动账号首次设密时使用已加密保存的原密码，不要求用户输入随机密码 */
    public boolean hasGeneratedCredentials() { return !generated.isEmpty(); }

    private void registerGuest() throws IOException {
        if (installationRegistered) return;
        String secret = store.read("guest_installation_secret");
        if (secret == null || !secret.matches("[a-f0-9]{64}")) {
            byte[] entropy = new byte[32];
            new SecureRandom().nextBytes(entropy);
            StringBuilder hex = new StringBuilder(64);
            for (byte value : entropy) {
                hex.append(Character.forDigit((value & 0xff) >>> 4, 16));
                hex.append(Character.forDigit(value & 15, 16));
            }
            secret = hex.toString();
            if (!store.write("guest_installation_secret", secret)) return;
        }
        client.registerInstallation(secret, deviceType);
        installationRegistered = true;
    }

    /** 离线昵称仅用于界面说明，绝不能作为云片库的授权依据 */
    public String offlineDisplayName() {
        return displayName;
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

    /** 启动时网络不可用则保留刷新会话，由账号页提供重试 */
    public CmsAccountClient.Profile loadProfile() throws IOException {
        if (!hasSession()) return null;
        try {
            return loadMemberProfile();
        } catch (CmsAccountClient.Failure failure) {
            if (failure.expired) throw failure;
            return null;
        } catch (IOException offline) {
            return null;
        }
    }

    /** 只接受服务端返回的当前会员资料，离线显示名不参与归属判定 */
    public CmsAccountClient.Profile loadMemberProfile() throws IOException {
        return authorized(
                new Authorized<CmsAccountClient.Profile>() {
                    @Override
                    public CmsAccountClient.Profile run(String token) throws IOException {
                        CmsAccountClient.Profile current = client.profile(token);
                        if (!current.id.equals(memberId)) {
                            clear();
                            throw new CmsAccountClient.Failure(true, true);
                        }
                        if (!displayName.equals(current.nickName)) {
                            displayName = current.nickName;
                            persist();
                        }
                        profile = current;
                        return current;
                    }
                });
    }

    /** 读取后的资料整组保存，避免更改昵称时意外清除头像和邮箱 */
    public void updateProfile(final String name, final String portrait, final String email)
            throws IOException {
        authorized(
                new Authorized<Void>() {
                    @Override
                    public Void run(String token) throws IOException {
                        client.updateProfile(token, name, portrait, email);
                        return null;
                    }
                });
    }

    /** 服务端改密成功后注销本地令牌，需要用新密码重新登录 */
    public void changePassword(final String old, final String changed) throws IOException {
        authorized(
                new Authorized<Void>() {
                    @Override
                    public Void run(String token) throws IOException {
                        client.changePassword(token, generated.isEmpty() ? old : generated.substring(13), changed);
                        return null;
                    }
                });
        clear();
    }

    /** 仅发送用户确认的标题与正文 */
    public void feedback(final String title, final String content) throws IOException {
        authorized(
                new Authorized<Void>() {
                    @Override
                    public Void run(String token) throws IOException {
                        client.feedback(token, title, content);
                        return null;
                    }
                });
    }

    public boolean logoutAll() throws IOException {
        authorized(
                new Authorized<Void>() {
                    @Override
                    public Void run(String token) throws IOException {
                        client.logoutAll(token);
                        return null;
                    }
                });
        return clear();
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
                if (refreshed || !failure.expired || !hasSession()) throw failure;
                renew();
                return operation.run(access);
            }
        } catch (CmsAccountClient.Failure failure) {
            if (failure.expired) clear();
            throw failure;
        }
    }

    /** 轮换成功后先保存新凭证；即使后续资料读取断网也可再次恢复 */
    private void renew() throws IOException {
        CmsAccountClient.Credentials changed;
        try {
            changed = client.refresh(refresh);
        } catch (CmsAccountClient.Failure failure) {
            if (!failure.expired || generated.isEmpty()) throw failure;
            // 与 TV 一样只登录原自动账号，绝不通过注册替换已有会员。
            try {
                changed = client.authenticate(false, generated.substring(0, 12), generated.substring(13), "",
                        installId(), deviceType);
            } catch (CmsAccountClient.Failure denied) {
                if (denied.rejected) throw failure;
                throw denied;
            }
        }
        if (!memberId.equals(changed.memberId)) throw new CmsAccountClient.Failure(true, true);
        adopt(changed);
    }

    /** 在内存使用访问令牌，磁盘只保存与会员绑定的刷新凭证和显示名 */
    private void adopt(CmsAccountClient.Credentials credentials) throws IOException {
        access = credentials.access;
        refresh = credentials.refresh;
        persist();
    }

    /** 更新失败时优先移除可能属于上一会话的旧记录 */
    private void persist() throws IOException {
        if (!store.write(
                        "refresh",
                        CmsAccountClient.fields(
                                        "memberId",
                                        memberId,
                                        "refreshToken",
                                        refresh,
                                        "displayName",
                                        displayName,
                                        "accountName", accountName,
                                        "generated", generated)
                                .toString())) {
            boolean erased = eraseSavedSession();
            // 自动账号必须持久化成功才确认完成；失败保留待注册记录用于恢复。
            if (automaticRegistration || !erased) {
                refresh = access = memberId = displayName = accountName = generated = "";
                profile = null;
                throw new IOException("Cannot replace saved CMS session");
            }
        }
    }

    /** 本机优先退出；远端使用同一会话的访问令牌、刷新令牌成对撤销 */
    public LogoutResult logout() {
        String previousRefresh = hasSession() ? refresh : "";
        String previousAccess = access;
        String previousOwner = memberId;
        boolean localErased = clear();
        if (automaticRegistration) localErased &= store.write(setupKey, COMPLETE);
        if (previousRefresh.isEmpty()) return new LogoutResult(localErased, false);
        try {
            if (!previousAccess.isEmpty()) {
                try {
                    client.logout(previousAccess, previousRefresh);
                    return new LogoutResult(localErased, true);
                } catch (CmsAccountClient.Failure failure) {
                    if (!failure.expired) return new LogoutResult(localErased, false);
                }
            }
            // 冷启动退出或访问令牌过期时只轮换一次，且绝不撤销另一个会员的会话。
            CmsAccountClient.Credentials pair = client.refresh(previousRefresh);
            if (!previousOwner.equals(pair.memberId)) return new LogoutResult(localErased, false);
            client.logout(pair.access, pair.refresh);
            return new LogoutResult(localErased, true);
        } catch (IOException offline) {
            return new LogoutResult(localErased, false);
        }
    }

    /** 网关没有返回 expiresIn，以 401 触发一次令牌轮换，不猜测有效期 */
    private boolean accessUsable() {
        return !access.isEmpty();
    }

    /** 本地退出同时清除内存中的已验证身份和只读显示信息 */
    private boolean clear() {
        refresh = access = memberId = displayName = accountName = generated = "";
        profile = null;
        return eraseSavedSession();
    }

    public boolean eraseSavedSession() {
        return store.write("refresh", "");
    }

    private String installId() {
        if (device.isEmpty()) {
            device = store.read("install");
            if (device == null || device.isEmpty()) {
                device = UUID.randomUUID().toString();
                store.write("install", device);
            }
        }
        return device;
    }
}
