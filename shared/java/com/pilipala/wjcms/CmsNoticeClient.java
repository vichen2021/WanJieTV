package com.pilipala.wjcms;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import javax.net.ssl.HttpsURLConnection;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

/** 手机标准版与 Lite 共用的星汇产品公告接口 */
public final class CmsNoticeClient {
    static final String ROOT = "/api/public/products/wjys/";
    static final String CLIENT = "wjys-app";
    private static final int MAX_NOTICES = 10;
    private static final int MAX_RESPONSE_BYTES = 256 * 1024;
    private static final int TIMEOUT_MILLIS = 5000;
    private static final long BODY_TIMEOUT_NANOS = 10_000_000_000L;
    private static final Pattern DATE = Pattern.compile("^\\d{4}-\\d{2}-\\d{2}(?:[T ].*)?$");

    public interface ConnectionConfigurer {
        void configure(HttpsURLConnection connection) throws IOException;
    }

    public interface ConnectionCloser {
        void close(HttpsURLConnection connection);
    }

    public static final class Notice {
        public final String id;
        public final String title;
        public final String intro;
        public final String content;
        public final boolean isTop;

        /** 运营要求用户确认的公告 */
        public final boolean isForce;

        public final String date;

        Notice(JSONObject item) {
            id = text(item, "id");
            title = text(item, "title");
            intro = text(item, "intro");
            content = text(item, "content");
            isTop = Boolean.TRUE.equals(item.opt("isTop"));
            isForce = Boolean.TRUE.equals(item.opt("isForce"));
            String time = text(item, "creationTime");
            date = DATE.matcher(time).matches() ? time.substring(0, 10) : "";
        }

        public String metadata() {
            if (!isTop) return date;
            return date.isEmpty() ? "置顶" : "置顶 · " + date;
        }

        public String body() {
            if (!content.isEmpty()) return content;
            return intro.isEmpty() ? "暂无正文" : intro;
        }
    }

    final URL endpoint;

    public CmsNoticeClient(String origin) {
        endpoint = endpoint(origin);
    }

    public boolean isConfigured() {
        return endpoint != null;
    }

    public List<Notice> fetch(ConnectionConfigurer configurer) throws IOException, JSONException {
        return fetch(configurer, null);
    }

    public List<Notice> fetch(ConnectionConfigurer configurer, ConnectionCloser closer)
            throws IOException, JSONException {
        if (!isConfigured()) throw new IOException("CMS origin is unavailable");
        return readResponse((HttpsURLConnection) endpoint.openConnection(), configurer, closer);
    }

    private static URL endpoint(String origin) {
        return endpoint(origin, ROOT + "app/notice/list?maxResultCount=" + MAX_NOTICES);
    }

    static URL endpoint(String origin, String resource) {
        if (origin == null || origin.isEmpty() || origin.length() > 320) return null;
        try {
            URI uri = new URI(origin).parseServerAuthority();
            String path = uri.getRawPath();
            int port = uri.getPort();
            if (!"https".equalsIgnoreCase(uri.getScheme())
                    || uri.getHost() == null
                    || uri.getRawAuthority().endsWith(":")
                    || uri.getRawAuthority().contains("%")
                    || uri.getRawUserInfo() != null
                    || uri.getRawQuery() != null
                    || uri.getRawFragment() != null
                    || !(path.isEmpty() || path.equals("/"))
                    || port == 0
                    || port > 65535) return null;
            return new URL(
                    "https",
                    uri.getHost().toLowerCase(java.util.Locale.US),
                    port == 443 ? -1 : port,
                    resource);
        } catch (URISyntaxException | IOException invalid) {
            return null;
        }
    }

    static List<Notice> readResponse(
            HttpsURLConnection connection, ConnectionConfigurer configurer, ConnectionCloser closer)
            throws IOException, JSONException {
        try {
            if (configurer != null) configurer.configure(connection);
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(TIMEOUT_MILLIS);
            connection.setReadTimeout(TIMEOUT_MILLIS);
            connection.setUseCaches(false);
            connection.setRequestMethod("GET");
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("X-CMS-Client", CLIENT);
            if (connection.getResponseCode() != 200)
                throw new IOException("Unexpected CMS HTTP status");
            if (connection.getContentLength() > MAX_RESPONSE_BYTES)
                throw new IOException("CMS response is too large");
            InputStream input = connection.getInputStream();
            try {
                return parse(readBody(input));
            } finally {
                input.close();
            }
        } finally {
            if (closer == null) connection.disconnect();
            else closer.close(connection);
        }
    }

    static String readBody(InputStream input) throws IOException {
        return readBody(input, MAX_RESPONSE_BYTES);
    }

    static String readBody(InputStream input, int maxBytes) throws IOException {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        long start = System.nanoTime();
        int count;
        while ((count = input.read(buffer)) != -1) {
            if (Thread.currentThread().isInterrupted()
                    || System.nanoTime() - start > BODY_TIMEOUT_NANOS)
                throw new IOException("CMS response read interrupted");
            if (count > maxBytes - body.size()) throw new IOException("CMS response is too large");
            body.write(buffer, 0, count);
        }
        return body.toString("UTF-8");
    }

    /** 公告接口直接返回数组，沿用有界 JSON 解析及去重校验 */
    static List<Notice> parse(String json) throws IOException, JSONException {
        checkDepth(json);
        JSONTokener tokens = new JSONTokener(json);
        Object value = tokens.nextValue();
        if (!(value instanceof JSONArray) || tokens.nextClean() != 0)
            throw new IOException("Invalid CMS notice list");
        JSONArray data = (JSONArray) value;
        if (data.length() > MAX_NOTICES) throw new IOException("Invalid CMS notice list");
        List<Notice> notices = new ArrayList<>(data.length());
        Set<String> ids = new HashSet<>();
        for (int i = 0; i < data.length(); i++) {
            Notice notice = new Notice(data.getJSONObject(i));
            if (notice.id.isEmpty() || notice.title.isEmpty() || !ids.add(notice.id))
                throw new IOException("Invalid CMS notice");
            notices.add(notice);
        }
        return notices;
    }

    static JSONObject parseObject(String json) throws IOException, JSONException {
        JSONTokener tokens = new JSONTokener(json);
        // Android's JSON parser is recursive. Guard its stack before reading external content.
        checkDepth(json);
        Object root = tokens.nextValue();
        if (!(root instanceof JSONObject) || tokens.nextClean() != 0)
            throw new IOException("Invalid CMS response");
        return (JSONObject) root;
    }

    private static void checkDepth(String json) throws IOException {
        boolean quoted = false;
        int depth = 0;
        for (int i = 0; i < json.length(); i++) {
            char value = json.charAt(i);
            if (value == 0) throw new IOException("Invalid CMS JSON character");
            if (quoted) {
                if (value == '\\') i++;
                else if (value == '"') quoted = false;
            } else if (value == '"') {
                quoted = true;
            } else if (value == '/' || value == '#' || value == '\'') {
                throw new IOException("Invalid CMS JSON syntax");
            } else if (value == '[' || value == '{') {
                if (++depth > 16) throw new IOException("CMS response nesting limit exceeded");
            } else if (value == ']' || value == '}') {
                if (--depth < 0) throw new IOException("Invalid CMS response nesting");
            }
        }
        if (quoted || depth != 0) throw new IOException("Incomplete CMS response");
    }

    static String text(JSONObject item, String property) {
        Object value = item.opt(property);
        return value instanceof String ? ((String) value).trim() : "";
    }
}
