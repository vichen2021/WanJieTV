package com.pilipala.wjcms;

import java.io.IOException;
import java.net.URLEncoder;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Signed-in collection operations for content with an official source/item identity. */
public final class CmsLibrary {
    private static final String FAVORITE = "/api/app/member/favorite";
    private static final String HISTORY = "/api/app/member/history";
    private static final int PAGE_SIZE = 20;

    public static final class Item {
        public final String source;
        public final String id;

        private Item(String source, String id) {
            this.source = source;
            this.id = id;
        }

        public static Item of(String source, String id) {
            return opaque(source, 128) && opaque(id, 512) ? new Item(source, id) : null;
        }

        private static boolean opaque(String value, int max) {
            if (value == null || value.trim().isEmpty() || value.length() > max || value.contains("://"))
                return false;
            for (int i = 0; i < value.length(); i++)
                if (Character.isISOControl(value.charAt(i))) return false;
            return true;
        }

        private String query() throws IOException {
            return "?sourceKey=" + URLEncoder.encode(source, "UTF-8") + "&itemId=" + URLEncoder.encode(id, "UTF-8");
        }
    }

    public static final class Row {
        public final String recordId;
        public final Item item;
        public final String name;
        public final String subtitle;
        public final String line;
        public final String episode;
        public final int seekSeconds;
        public final int totalSeconds;

        private Row(JSONObject value) {
            recordId = CmsNoticeClient.text(value, "id");
            item = Item.of(CmsNoticeClient.text(value, "sourceKey"), CmsNoticeClient.text(value, "itemId"));
            name = CmsNoticeClient.text(value, "vodName");
            subtitle = CmsNoticeClient.text(value, "subTitle");
            line = CmsNoticeClient.text(value, "source");
            episode = CmsNoticeClient.text(value, "fj");
            seekSeconds = Math.max(0, value.optInt("seek", 0));
            totalSeconds = Math.max(0, value.optInt("total", 0));
        }
    }

    public static final class Page {
        public final List<Row> rows;
        public final boolean more;

        Page(List<Row> rows, boolean more) {
            this.rows = rows;
            this.more = more;
        }
    }

    private final CmsAccountSession session;

    CmsLibrary(CmsAccountSession session) {
        this.session = session;
    }

    public boolean checked(Item item) throws IOException {
        Object result = send("GET", FAVORITE + "/check" + item.query(), null, false);
        if (!(result instanceof Boolean)) throw new IOException("Invalid CMS favorite state");
        return (Boolean) result;
    }

    public boolean setFavorite(Item item, String name, boolean desired) throws IOException {
        JSONObject body = CmsAccountClient.fields("sourceKey", item.source, "itemId", item.id, "vodName", name);
        put(body, "isFavorited", desired);
        Object data = send("POST", FAVORITE + "/toggle", body, false);
        if (!(data instanceof JSONObject)) throw new IOException("Invalid CMS favorite confirmation");
        Object state = ((JSONObject) data).opt("isFavorited");
        if (!(state instanceof Boolean)) throw new IOException("Missing CMS favorite state");
        return (Boolean) state;
    }

    public Row last(Item item) throws IOException {
        Object data = send("GET", HISTORY + "/last" + item.query(), null, false);
        if (data == null || data == JSONObject.NULL) return null;
        if (!(data instanceof JSONObject)) throw new IOException("Invalid CMS viewing record");
        Row row = new Row((JSONObject) data);
        if (row.item == null || !row.item.source.equals(item.source) || !row.item.id.equals(item.id))
            throw new IOException("CMS viewing record identity mismatch");
        return row;
    }

    public Page list(boolean history, int offset) throws IOException {
        Object data = send("GET", (history ? HISTORY : FAVORITE)
                + "/list?skipCount=" + offset + "&maxResultCount=" + PAGE_SIZE, null, false);
        if (!(data instanceof JSONObject)) throw new IOException("Invalid CMS library response");
        JSONObject envelope = (JSONObject) data;
        JSONArray values = envelope.optJSONArray("items");
        if (values == null || values.length() > PAGE_SIZE) throw new IOException("Invalid CMS library page");
        List<Row> rows = new ArrayList<>();
        for (int i = 0; i < values.length(); i++) {
            JSONObject value = values.optJSONObject(i);
            if (value != null) rows.add(new Row(value));
        }
        return new Page(rows, offset + values.length() < envelope.optInt("totalCount", 0));
    }

    public void record(Item item, String name, String episode, String line, long seekMillis,
            long totalMillis, String subtitle, long playedMillis) throws IOException {
        JSONObject body = CmsAccountClient.fields("sourceKey", item.source, "itemId", item.id, "vodName", name,
                "fj", episode, "source", line, "subTitle", subtitle);
        put(body, "seek", seconds(seekMillis));
        put(body, "total", seconds(totalMillis));
        SimpleDateFormat date = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US);
        date.setTimeZone(TimeZone.getTimeZone("UTC"));
        put(body, "playedAt", date.format(new Date(playedMillis)));
        send("POST", HISTORY + "/record", body, true);
    }

    public void deleteHistory(String id) throws IOException {
        if (!id.matches("[A-Fa-f0-9]{8}(?:-[A-Fa-f0-9]{4}){3}-[A-Fa-f0-9]{12}"))
            throw new IOException("Invalid CMS record identifier");
        JSONObject body = new JSONObject();
        put(body, "ids", new JSONArray().put(id));
        send("DELETE", HISTORY, body, true);
    }

    public void clearHistory() throws IOException {
        send("DELETE", HISTORY + "/clear", null, true);
    }

    private Object send(final String method, final String path, final JSONObject body, final boolean empty)
            throws IOException {
        return session.authorized(new CmsAccountSession.Authorized<Object>() {
            @Override public Object run(String token) throws IOException {
                JSONObject response = session.request(method, path, token, body, empty);
                return response == null ? null : response.opt("data");
            }
        });
    }

    private static int seconds(long milliseconds) {
        return (int) Math.min(Integer.MAX_VALUE, Math.max(0, milliseconds / 1000));
    }

    private static void put(JSONObject target, String key, Object value) throws IOException {
        try { target.put(key, value); }
        catch (JSONException invalid) { throw new IOException("Invalid CMS library request"); }
    }
}
