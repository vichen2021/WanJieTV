package com.pilipala.wjcms;

import android.content.Context;
import java.io.IOException;
import java.io.InputStream;

/** Reads the CMS origin supplied by the Android and Lite build scripts. */
public final class CmsNoticeConfig {
    private CmsNoticeConfig() {}

    public static CmsNoticeClient client(Context context) {
        return new CmsNoticeClient(origin(context));
    }

    private static String origin(Context context) {
        byte[] bytes = new byte[321];
        try {
            InputStream stream = context.getAssets().open("wj_cms_origin.txt");
            try {
                int length = 0;
                while (length < bytes.length) {
                    int count = stream.read(bytes, length, bytes.length - length);
                    if (count == -1) return new String(bytes, 0, length, "UTF-8");
                    length += count;
                }
            } finally {
                stream.close();
            }
        } catch (IOException unavailable) {
            return "";
        }
        return "";
    }
}
