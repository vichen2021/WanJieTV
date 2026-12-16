package com.pilipala.wjcms;

import java.io.IOException;
import java.security.SecureRandom;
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
    private static final String SETUP = "tv_account_setup";
    private static final String COMPLETE = "complete";
    private volatile String refresh;
    private volatile CmsAccountClient.Profile display;
    private String generated = "";
    private String access = "";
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
        adopt(credentials, current, recovery);
        store.write(SETUP, COMPLETE);
        profile = current;
        return current;
    }

    /** Display only. Library ownership always requires verifiedMemberId(). */
    public CmsAccountClient.Profile displayProfile() { return display; }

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

    public void start(boolean privateMode) {
        if (privateMode) return;
        enqueue(new Runnable() {
            @Override public void run() {
                try {
                    restoreOrRegister();
                } catch (IOException unavailable) {
                    // Interactive account actions remain available for retry.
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
        if (display != null && !current.id.equals(display.id)) throw new CmsAccountClient.Failure(true, true);
        if (display == null || !current.nickName.equals(display.nickName) || !current.groupName.equals(display.groupName)) {
            save(refresh, current, generated);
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

    // Commit owner, generated credentials and token together in the encrypted origin store.
    private boolean save(String token, CmsAccountClient.Profile owner, String recovery) throws IOException {
        if (owner == null) return store.write("refresh", token);
        return store.write("refresh", CmsAccountClient.fields("refresh", token, "id", owner.id,
                "nick", owner.nickName, "isMember", Boolean.toString(!owner.groupName.isEmpty()),
                "generated", recovery).toString());
    }

    private synchronized void adopt(CmsAccountClient.Credentials credentials, CmsAccountClient.Profile owner,
            String recovery) throws IOException {
        if (!save(credentials.refresh, owner, recovery)) throw new IOException("Account storage unavailable");
        display = owner;
        generated = recovery;
        access = credentials.access;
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

    private synchronized boolean clear() {
        display = null;
        generated = "";
        refresh = "";
        access = "";
        profile = null;
        return eraseSavedSession();
    }

    public boolean eraseSavedSession() {
        return store.write("refresh", "");
    }
}
