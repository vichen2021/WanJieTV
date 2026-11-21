package com.pilipala.marcomovie;

import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public final class NoticeRequestScopeChecks {
    public static void main(String[] args) throws Exception {
        RequestScope completed = new RequestScope();
        TestConnection first = new TestConnection();
        completed.call(
                () -> {
                    RequestScope.attach(first);
                    RequestScope.closeAttached(first);
                    return null;
                });
        completed.cancel();
        check(first.disconnects.get() == 1, "normal completion closes its socket");

        RequestScope cancelled = new RequestScope();
        TestConnection second = new TestConnection();
        cancelled.call(
                () -> {
                    RequestScope.attach(second);
                    cancelled.cancel();
                    check(
                            second.closed.await(3, TimeUnit.SECONDS),
                            "cancellation closes its socket");
                    RequestScope.closeAttached(second);
                    return null;
                });
        check(second.disconnects.get() == 1, "cancelled socket closed exactly once");
        System.out.println(
                "CMS notice request cancellation and connection ownership checks passed");
    }

    private static void check(boolean condition, String label) {
        if (!condition) throw new AssertionError(label);
    }

    private static final class TestConnection extends HttpURLConnection {
        final AtomicInteger disconnects = new AtomicInteger();
        final CountDownLatch closed = new CountDownLatch(1);

        TestConnection() throws Exception {
            super(new URL("https://cms.example.test"));
        }

        @Override
        public void connect() {}

        @Override
        public boolean usingProxy() {
            return false;
        }

        @Override
        public void disconnect() {
            disconnects.incrementAndGet();
            closed.countDown();
        }
    }
}
