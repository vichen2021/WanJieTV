package com.pilipala.wjcms;

import java.io.IOException;
import java.util.UUID;

/** All operations for one origin run serially on the account worker. */
public final class CmsAccountSession {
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
    private CmsAccountClient.Profile profile;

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
