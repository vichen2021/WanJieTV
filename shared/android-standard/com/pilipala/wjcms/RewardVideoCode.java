package com.pilipala.wjcms;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import javax.net.ssl.HttpsURLConnection;

final class RewardVideoCode {
    private static final int LIMIT = 1024 * 1024;

    static Bitmap load(String address) {
        HttpsURLConnection connection = null;
        try {
            connection = (HttpsURLConnection) new URL(RewardVideo.https(address)).openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setConnectTimeout(5000);
            connection.setReadTimeout(5000);
            if (connection.getResponseCode() != 200 || connection.getContentLength() > LIMIT) return null;
            ByteArrayOutputStream data = new ByteArrayOutputStream();
            try (InputStream input = connection.getInputStream()) {
                byte[] chunk = new byte[8192];
                int n;
                while ((n = input.read(chunk)) != -1) {
                    if (data.size() + n > LIMIT) return null;
                    data.write(chunk, 0, n);
                }
            }
            byte[] encoded = data.toByteArray();
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(encoded, 0, encoded.length, bounds);
            boolean supported = "image/png".equals(bounds.outMimeType) || "image/jpeg".equals(bounds.outMimeType);
            if (!supported || bounds.outWidth <= 0
                    || bounds.outHeight <= 0 || bounds.outWidth > 2048 || bounds.outHeight > 2048)
                return null;
            return BitmapFactory.decodeByteArray(encoded, 0, encoded.length);
        } catch (IOException unavailable) {
            return null;
        } finally {
            if (connection != null) connection.disconnect();
        }
    }
}
