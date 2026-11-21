package com.pilipala.wjcms;

import android.content.Context;
import android.content.SharedPreferences;
import java.security.MessageDigest;

/** Persists only encrypted installation and refresh values, isolated by HTTPS origin. */
public final class CmsEncryptedAccountStore implements CmsAccountSession.Store {
    public interface Cipher {
        String encrypt(String value) throws Exception;

        String decrypt(String value) throws Exception;
    }

    private final SharedPreferences preferences;
    private final String keyPrefix;
    private final Cipher cipher;

    public CmsEncryptedAccountStore(Context context, String origin, Cipher cipher) {
        preferences = context.getSharedPreferences("wj_cms_account", Context.MODE_PRIVATE);
        keyPrefix = storageKey(origin);
        this.cipher = cipher;
    }

    @Override
    public String read(String name) {
        try {
            String stored = preferences.getString(keyPrefix + name, "");
            if (!stored.isEmpty()) return cipher.decrypt(stored);
        } catch (Exception unavailable) {
            return "";
        }
        return "";
    }

    @Override
    public boolean write(String name, String value) {
        String key = keyPrefix + name;
        try {
            SharedPreferences.Editor editor = preferences.edit();
            if (value.isEmpty()) return editor.remove(key).commit();
            String encrypted = cipher.encrypt(value);
            return encrypted != null
                    && !encrypted.isEmpty()
                    && editor.putString(key, encrypted).commit();
        } catch (Exception unavailable) {
            return false;
        }
    }

    private static String storageKey(String origin) {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256").digest(origin.getBytes("UTF-8"));
            StringBuilder key = new StringBuilder("cms_");
            for (byte value : bytes) {
                int unsigned = value & 0xff;
                key.append(Character.forDigit(unsigned >> 4, 16));
                key.append(Character.forDigit(unsigned & 15, 16));
            }
            return key.append('_').toString();
        } catch (Exception impossible) {
            throw new IllegalStateException("CMS account storage unavailable");
        }
    }
}
