package com.pilipala.wjcms;

import java.io.IOException;
import java.security.SecureRandom;
import java.util.UUID;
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
    private final String deviceType;
    private String refresh;
    private String access = "";
    private String device = "";
    private long accessExpiresAt;
    private volatile CmsAccountClient.Profile profile;
    private boolean installationRegistered;

    public CmsAccountSession(CmsAccountClient client, Store store, String deviceType) {
        this.client = client;
        this.store = store;
        this.deviceType = deviceType;
    }

    public CmsAccountClient.Profile authenticate(
            boolean register, String username, String password, String nickname)
            throws IOException {
        CmsAccountClient.Credentials credentials =
                client.authenticate(
                        register, username, password, nickname, installId(), deviceType);
        adopt(credentials);
        profile = credentials.profile;
        return profile;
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
                    else registerGuest();
                } catch (IOException unavailable) {
                    // Interactive account actions remain available for retry.
                }
            }
        });
    }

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

    public CmsAccountClient.Profile loadMemberProfile() throws IOException {
        return authorized(new Authorized<CmsAccountClient.Profile>() {
            @Override public CmsAccountClient.Profile run(String token) throws IOException {
                CmsAccountClient.Profile current = client.memberProfile(token);
                if (profile != null && !current.id.equals(profile.id))
                    throw new CmsAccountClient.Failure(true, true);
                profile = current;
                return current;
            }
        });
    }

    public void updateProfile(final String name, final String portrait, final String email)
            throws IOException {
        authorized(new Authorized<Void>() {
            @Override public Void run(String token) throws IOException {
                client.updateProfile(token, name, portrait, email);
                return null;
            }
        });
    }

    public void changePassword(final String old, final String changed, final String confirmation)
            throws IOException {
        authorized(new Authorized<Void>() {
            @Override public Void run(String token) throws IOException {
                client.changePassword(token, old, changed, confirmation);
                return null;
            }
        });
    }

    public void feedback(final String type, final String content, final String contact) throws IOException {
        authorized(new Authorized<Void>() {
            @Override public Void run(String token) throws IOException {
                client.feedback(token, type, content, contact);
                return null;
            }
        });
    }

    public boolean logoutAll() throws IOException {
        authorized(new Authorized<Void>() {
            @Override public Void run(String token) throws IOException {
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
        if (changed.refresh.equals(refresh)) throw new CmsAccountClient.Failure(false, false);
        adopt(changed);
    }

    private void adopt(CmsAccountClient.Credentials credentials) {
        access = credentials.access;
        refresh = credentials.refresh;
        accessExpiresAt =
                System.nanoTime() + Math.min(credentials.expiresIn, 86_400L) * 1_000_000_000L;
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
        return !access.isEmpty() && System.nanoTime() - accessExpiresAt < 0;
    }

    private boolean revokeSession(String previousAccess, String previousRefresh) {
        try {
            if (!previousAccess.isEmpty()) {
                try {
                    client.logout(previousAccess);
                    return true;
                } catch (CmsAccountClient.Failure failure) {
                    if (!failure.expired) return false;
                }
            }
            if (previousRefresh.isEmpty()) return false;
            // The rotated credentials are used only to revoke this session.
            client.logout(client.refresh(previousRefresh).access);
            return true;
        } catch (IOException unavailable) {
            return false;
        }
    }

    private boolean clear() {
        refresh = "";
        access = "";
        accessExpiresAt = 0;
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
