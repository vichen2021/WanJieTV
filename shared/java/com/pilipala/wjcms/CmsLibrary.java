package com.pilipala.wjcms;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** 只为已核实的官方影片读写当前会员的收藏、历史和续播 */
public final class CmsLibrary {
    private static final String FAVORITE = CmsAccountClient.ROOT + "cinema/library/favorite";
    private static final String HISTORY = CmsAccountClient.ROOT + "cinema/library/history";
    private static final int PAGE_SIZE = 20;

    public static final class Item {
        public final String source;
        public final String id;

        private Item(String source, String id) {
            this.source = source;
            this.id = id;
        }

        /** 会员片库只接受 Cinema 的影片 GUID */
        static Item of(String source, String id) {
            return "cinema".equals(source)
                            && id != null
                            && id.matches("[A-Fa-f0-9]{8}(?:-[A-Fa-f0-9]{4}){3}-[A-Fa-f0-9]{12}")
                    ? new Item(source, id.toLowerCase(java.util.Locale.US))
                    : null;
        }

        private String query() {
            return "?vodId=" + id;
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
            item =
                    Item.of(
                            "cinema",
                            CmsNoticeClient.text(
                                    value, value.has("vodId") ? "vodId" : "resourceId"));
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

    /** 读取服务端确认的收藏状态 */
    public boolean checked(Item item) throws IOException {
        Object result = send("GET", FAVORITE + "/check" + item.query(), null, false);
        if (result instanceof JSONObject) result = ((JSONObject) result).opt("isFavorited");
        if (!(result instanceof Boolean)) throw new IOException("Invalid CMS favorite state");
        return (Boolean) result;
    }

    /** 按目标状态修改收藏，不提交片源地址或本地元数据 */
    public boolean setFavorite(Item item, String name, boolean desired) throws IOException {
        JSONObject body = CmsAccountClient.fields("resourceId", item.id);
        put(body, "isFavorited", desired);
        Object data = send("POST", FAVORITE + "/toggle", body, false);
        if (!(data instanceof JSONObject))
            throw new IOException("Invalid CMS favorite confirmation");
        Object state = ((JSONObject) data).opt("isFavorited");
        if (!(state instanceof Boolean)) throw new IOException("Missing CMS favorite state");
        return (Boolean) state;
    }

    /** 读取本影片的最近记录，只有编号匹配才允许续播 */
    public Row last(Item item) throws IOException {
        Object data = send("GET", HISTORY + "/last" + item.query(), null, false);
        if (!(data instanceof JSONObject) || !((JSONObject) data).has("item"))
            throw new IOException("Missing CMS viewing record");
        data = ((JSONObject) data).opt("item");
        if (data == null || data == JSONObject.NULL) return null;
        if (!(data instanceof JSONObject)) throw new IOException("Invalid CMS viewing record");
        Row row = new Row((JSONObject) data);
        if (row.item == null
                || !row.item.source.equals(item.source)
                || !row.item.id.equals(item.id))
            throw new IOException("CMS viewing record identity mismatch");
        return row;
    }

    /** 用服务端总数判断后续分页 */
    public Page list(boolean history, int offset) throws IOException {
        Object data =
                send(
                        "GET",
                        (history ? HISTORY : FAVORITE)
                                + "/list?skipCount="
                                + offset
                                + "&maxResultCount="
                                + PAGE_SIZE,
                        null,
                        false);
        if (!(data instanceof JSONObject)) throw new IOException("Invalid CMS library response");
        JSONObject envelope = (JSONObject) data;
        JSONArray values = envelope.optJSONArray("items");
        if (values == null || values.length() > PAGE_SIZE)
            throw new IOException("Invalid CMS library page");
        List<Row> rows = new ArrayList<>();
        for (int i = 0; i < values.length(); i++) {
            JSONObject value = values.optJSONObject(i);
            if (value != null) rows.add(new Row(value));
        }
        return new Page(rows, offset + values.length() < envelope.optInt("totalCount", 0));
    }

    /** 上报官方影片进度，将毫秒转换为接口所需的整秒 */
    public void record(
            Item item,
            String name,
            String episode,
            String line,
            long seekMillis,
            long totalMillis,
            String subtitle,
            long playedMillis)
            throws IOException {
        JSONObject body =
                CmsAccountClient.fields(
                        "vodId", item.id, "fj", episode, "source", line, "subTitle", subtitle);
        put(
                body,
                "seek",
                seconds(totalMillis > 0 ? Math.min(totalMillis, seekMillis) : seekMillis));
        put(body, "total", seconds(totalMillis));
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

    /** 只通过当前会员的授权会话发送片库请求 */
    private Object send(
            final String method, final String path, final JSONObject body, final boolean empty)
            throws IOException {
        return session.authorized(
                new CmsAccountSession.Authorized<Object>() {
                    @Override
                    public Object run(String token) throws IOException {
                        return session.request(method, path, token, body, empty);
                    }
                });
    }

    private static int seconds(long milliseconds) {
        return (int) Math.min(Integer.MAX_VALUE, Math.max(0, milliseconds / 1000));
    }

    private static void put(JSONObject target, String key, Object value) throws IOException {
        try {
            target.put(key, value);
        } catch (JSONException invalid) {
            throw new IOException("Invalid CMS library request");
        }
    }
}
