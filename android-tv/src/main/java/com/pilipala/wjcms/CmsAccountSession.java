package com.pilipala.wjcms;

import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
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
    private String refresh;
    private String access = "";
    private volatile CmsAccountClient.Profile profile;

    public CmsAccountSession(CmsAccountClient client, Store store, String deviceType) {
        this.client = client;
        this.store = store;
    }

    public void sendSms(String phone) throws IOException {
        client.sendSms(phone);
    }

    public CmsAccountClient.Profile login(String phone, String code) throws IOException {
        CmsAccountClient.Credentials credentials = client.login(phone, code);
        CmsAccountClient.Profile current = client.profile(credentials.access);
        if (!current.id.equals(credentials.memberId)) throw new CmsAccountClient.Failure(false, true);
        adopt(credentials);
        profile = current;
        return current;
    }

    public boolean hasSession() {
        if (refresh == null) {
            String stored = store.read("refresh");
            refresh = CmsAccountClient.validToken(stored) ? stored : "";
        }
        return !refresh.isEmpty();
    }

    public static void enqueue(Runnable work) {
        WORKER.execute(work);
    }

    public void start(boolean privateMode) {
        if (privateMode) return;
        enqueue(new Runnable() {
            @Override public void run() {
                try {
                    if (hasSession()) loadProfile();
                } catch (IOException unavailable) {
                    // Interactive account actions remain available for retry.
                }
            }
        });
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

    public void feedback(final String content) throws IOException {
        authorized(token -> { client.feedback(token, content); return null; });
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

    private CmsAccountClient.Profile verifiedProfile() throws IOException {
        CmsAccountClient.Profile current = client.profile(access);
        if (profile != null && !current.id.equals(profile.id))
            throw new CmsAccountClient.Failure(true, true);
        profile = current;
        return current;
    }

    private void renew() throws IOException {
        CmsAccountClient.Credentials changed = client.refresh(refresh);
        if (profile != null && !profile.id.equals(changed.memberId)) throw new CmsAccountClient.Failure(true, true);
        if (changed.refresh.equals(refresh)) throw new CmsAccountClient.Failure(false, false);
        adopt(changed);
    }

    private void adopt(CmsAccountClient.Credentials credentials) {
        access = credentials.access;
        refresh = credentials.refresh;
        if (!store.write("refresh", refresh)) store.write("refresh", "");
    }

    public LogoutResult logout() {
        String previousRefresh = hasSession() ? refresh : "";
        String previousAccess = accessUsable() ? access : "";
        boolean localErased = clear();
        boolean serverConfirmed = revokeSession(previousAccess, previousRefresh);
        return new LogoutResult(localErased, serverConfirmed);
    }

    private boolean accessUsable() {
        // 只有服务端 401 才触发刷新，权限不足的 403 不轮换会话。
        return !access.isEmpty();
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

    private boolean clear() {
        refresh = "";
        access = "";
        profile = null;
        return eraseSavedSession();
    }

    public boolean eraseSavedSession() {
        return store.write("refresh", "");
    }
}
