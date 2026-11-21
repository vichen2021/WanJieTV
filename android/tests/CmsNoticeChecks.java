package com.pilipala.wjcms;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.security.cert.Certificate;
import java.util.List;
import javax.net.ssl.HttpsURLConnection;
import org.json.JSONException;

public final class CmsNoticeChecks {
    private static final String ORIGIN = "https://cms.example.test";
    private static final String ID = "81118ab1-35f5-4bd8-842c-ffd15162d14a";

    public static void main(String[] args) throws Exception {
        CmsNoticeClient client = new CmsNoticeClient(ORIGIN + "/");
        check(client.isConfigured(), "HTTPS origin is configured");
        check(
                (ORIGIN + "/api/app/notice/list?maxResultCount=10")
                        .equals(client.endpoint.toString()),
                "request path");
        for (String value :
                new String[] {
                    "",
                    "http://cms.example.test",
                    ORIGIN + "/base",
                    ORIGIN + "/%2f",
                    ORIGIN + "/?",
                    ORIGIN + "#",
                    ORIGIN + ":",
                    ORIGIN + ":65536",
                    "https://user@cms.example.test",
                    "https:///cms.example.test"
                }) {
            check(!new CmsNoticeClient(value).isConfigured(), "rejects " + value);
        }
        check(new CmsNoticeClient(ORIGIN + ":8443").isConfigured(), "explicit HTTPS port");

        String row =
                "{\"id\":\""
                        + ID
                        + "\",\"title\":\"维护通知\",\"intro\":null,"
                        + "\"content\":\"第一段\\n第二段 https://example.test\",\"isTop\":true,"
                        + "\"isForce\":false,\"creationTime\":\"2026-11-21T07:08:09Z\"}";
        FakeConnection response =
                new FakeConnection(client.endpoint, 200, envelope("[" + row + "]"));
        List<CmsNoticeClient.Notice> items = CmsNoticeClient.readResponse(response, null, null);
        check(items.size() == 1, "one notice");
        check(items.get(0).id.equals(ID), "stable notice id");
        check(items.get(0).title.equals("维护通知"), "Unicode title");
        check(items.get(0).intro.isEmpty(), "optional intro");
        check(items.get(0).content.equals("第一段\n第二段 https://example.test"), "multiline text");
        check(items.get(0).isTop && items.get(0).date.equals("2026-11-21"), "notice metadata");
        check(
                CmsNoticeClient.parse(envelope("[" + row.replace("T07:08:09Z", " 18:14:49") + "]"))
                        .get(0)
                        .metadata()
                        .equals("置顶 · 2026-11-21"),
                "CMS wall-clock date");
        check(response.disconnected, "transport released");
        check(CmsNoticeClient.parse(envelope("[]")).isEmpty(), "empty notices");
        fails(() -> CmsNoticeClient.parse("{\"statusCode\":400,\"succeeded\":false,\"data\":[]}"));
        fails(() -> CmsNoticeClient.parse("{\"statusCode\":200,\"succeeded\":false,\"data\":[]}"));
        fails(() -> CmsNoticeClient.parse("{\"statusCode\":200,\"succeeded\":true,\"data\":null}"));
        fails(
                () ->
                        CmsNoticeClient.parse(
                                "{\"statusCode\":200,\"succeeded\":true,\"data\":[],\"errors\":[\"denied\"]}"));
        fails(() -> CmsNoticeClient.parse(envelope("[{\"id\":1,\"title\":true}]")));
        fails(() -> CmsNoticeClient.parse(envelope("[]") + "extra"));
        fails(() -> CmsNoticeClient.parse("/* comment */" + envelope("[]")));
        String nested = envelope("[]").replace("null", "[".repeat(24) + "null" + "]".repeat(24));
        fails(() -> CmsNoticeClient.parse(nested));

        FakeConnection redirect = new FakeConnection(client.endpoint, 302, envelope("[]"));
        fails(() -> CmsNoticeClient.readResponse(redirect, null, null));
        check(redirect.disconnected && !redirect.readBody, "redirect not read");
        fails(
                () ->
                        CmsNoticeClient.readResponse(
                                new FakeConnection(client.endpoint, 503, envelope("[]")),
                                null,
                                null));
        StringBuilder huge = new StringBuilder();
        for (int i = 0; i < 300000; i++) huge.append(' ');
        fails(
                () ->
                        CmsNoticeClient.readResponse(
                                new FakeConnection(client.endpoint, 200, huge.toString()),
                                null,
                                null));
        System.out.println(
                "CMS notice origin, endpoint, envelope, limits, and transport checks passed");
        if (args.length == 1) {
            check(!new CmsNoticeClient(args[0]).fetch(null).isEmpty(), "populated HTTPS fixture");
            System.out.println("CMS notice HTTPS fixture passed");
        }
    }

    private static String envelope(String array) {
        return "{\"statusCode\":200,\"succeeded\":true,\"data\":" + array + ",\"errors\":null}";
    }

    private static void check(boolean condition, String label) {
        if (!condition) throw new AssertionError(label);
    }

    private static void fails(Action action) throws Exception {
        try {
            action.run();
            throw new AssertionError("invalid CMS notice response was accepted");
        } catch (IOException | JSONException expected) {
            // Expected transport or decoding failure.
        }
    }

    private interface Action {
        void run() throws Exception;
    }

    private static final class FakeConnection extends HttpsURLConnection {
        private final int status;
        private final byte[] body;
        boolean disconnected;
        boolean readBody;

        FakeConnection(URL url, int status, String body) throws IOException {
            super(url);
            this.status = status;
            this.body = body.getBytes("UTF-8");
        }

        @Override
        public int getResponseCode() {
            check(!getInstanceFollowRedirects(), "redirect following disabled");
            check(getConnectTimeout() > 0 && getReadTimeout() > 0, "timeouts set");
            check("GET".equals(getRequestMethod()), "request method");
            check("application/json".equals(getRequestProperty("Accept")), "JSON requested");
            return status;
        }

        @Override
        public InputStream getInputStream() {
            readBody = true;
            return new ByteArrayInputStream(body);
        }

        @Override
        public void connect() {}

        @Override
        public void disconnect() {
            disconnected = true;
        }

        @Override
        public boolean usingProxy() {
            return false;
        }

        @Override
        public String getCipherSuite() {
            return null;
        }

        @Override
        public Certificate[] getLocalCertificates() {
            return null;
        }

        @Override
        public Certificate[] getServerCertificates() {
            return null;
        }
    }
}
