package com.bj.qmj.boxidentity;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.Process;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;

/** 随固件预装。只允许装机工位制备、同签名正式版 TV 对用途固定的挑战签名。 */
public final class BoxIdentityProvider extends ContentProvider {
    private static final String KEY = "wjys-box-v1";
    private static final String CLIENT = "com.bj.qmj.xh";

    @Override public boolean onCreate() { return true; }

    @Override public synchronized Bundle call(String method, String argument, Bundle extras) {
        int uid = Binder.getCallingUid();
        PackageManager pm = getContext().getPackageManager();
        boolean provision = "provision".equals(method);
        try {
            if (provision) {
                // 工厂 shell 只取得公钥指纹；重复执行不得轮换已有密钥。
                if (uid != 2000 && uid != 0) throw new SecurityException();
            } else if (!CLIENT.equals(getCallingPackage())
                    || pm.checkSignatures(uid, Process.myUid()) != PackageManager.SIGNATURE_MATCH
                    || (pm.getApplicationInfo(CLIENT, 0).flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
                throw new SecurityException();
            }
            KeyStore store = KeyStore.getInstance("AndroidKeyStore");
            store.load(null);
            if (!store.containsAlias(KEY)) {
                // 恢复出厂后不得由普通播放自动生成新身份。
                if (!provision) return null;
                KeyPairGenerator generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore");
                generator.initialize(new KeyGenParameterSpec.Builder(KEY, KeyProperties.PURPOSE_SIGN)
                        .setAlgorithmParameterSpec(new ECGenParameterSpec("secp256r1"))
                        .setDigests(KeyProperties.DIGEST_SHA256).build());
                generator.generateKeyPair();
            }
            Bundle result = new Bundle();
            byte[] spki = store.getCertificate(KEY).getPublicKey().getEncoded();
            if (provision || "identity".equals(method)) {
                StringBuilder number = new StringBuilder();
                for (byte b : MessageDigest.getInstance("SHA-256").digest(spki)) {
                    number.append(Character.forDigit((b >> 4) & 15, 16)).append(Character.forDigit(b & 15, 16));
                }
                result.putString("boxNo", number.toString());
            } else if ("sign".equals(method) && argument != null && argument.matches("tv-(use|show)-v1:[0-9]{10}:[a-f0-9]{64}")) {
                Signature signature = Signature.getInstance("SHA256withECDSA");
                signature.initSign((PrivateKey) store.getKey(KEY, null));
                signature.update(argument.getBytes(StandardCharsets.UTF_8));
                result.putString("signature", Base64.encodeToString(signature.sign(), Base64.NO_WRAP));
                result.putString("publicKey", Base64.encodeToString(spki, Base64.NO_WRAP));
            } else return null;
            return result;
        } catch (GeneralSecurityException | IOException | PackageManager.NameNotFoundException unavailable) {
            return null;
        }
    }

    @Override public Cursor query(Uri uri, String[] columns, String filter, String[] args, String order) { return null; }
    @Override public String getType(Uri uri) { return null; }
    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri uri, String filter, String[] args) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri, ContentValues values, String filter, String[] args) { throw new UnsupportedOperationException(); }
}
