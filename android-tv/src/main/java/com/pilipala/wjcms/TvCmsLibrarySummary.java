package com.pilipala.wjcms;

import java.io.IOException;
import org.json.JSONObject;

/** TV-only count query; reuses the account session's token refresh and owner checks. */
public final class TvCmsLibrarySummary {
    private TvCmsLibrarySummary() {}
    public static int count(CmsAccountSession session, boolean history) throws IOException {
        return session.authorized(token -> {
            JSONObject reply = session.request("GET", "/api/app/member/"
                    + (history ? "history" : "favorite") + "/list?skipCount=0&maxResultCount=1", token, null, false);
            JSONObject data = reply == null ? null : reply.optJSONObject("data");
            if (data == null) throw new IOException("Invalid library count");
            return Math.max(0, data.optInt("totalCount", 0));
        });
    }
}
