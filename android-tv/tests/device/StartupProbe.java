package com.pilipala.marcomovie;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewTreeObserver;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;

/** Measures app startup after process creation, independently of the launcher's starting window. */
public final class StartupProbe extends Instrumentation {
    private final CountDownLatch ready = new CountDownLatch(1);
    private MainActivity activity;
    private boolean firstAppDrawHasBrand;
    private boolean brandGivesFocusToHome;

    @Override
    public void onCreate(Bundle args) {
        super.onCreate(args);
        start();
    }

    @Override
    public void callActivityOnCreate(Activity created, Bundle state) {
        super.callActivityOnCreate(created, state);
        if (!(created instanceof MainActivity)) return;
        MainActivity host = (MainActivity) created;
        activity = host;
        View decor = host.getWindow().getDecorView();
        decor.getViewTreeObserver()
                .addOnPreDrawListener(
                        new ViewTreeObserver.OnPreDrawListener() {
                            boolean first = true;

                            @Override
                            public boolean onPreDraw() {
                                if (first) {
                                    first = false;
                                    StartupIntro intro = host.startupIntro;
                                    firstAppDrawHasBrand =
                                            intro != null
                                                    && intro.isShown()
                                                    && intro.artwork.getDrawable() != null
                                                    && intro.artwork.getWidth() > 0
                                                    && intro.artwork.getHeight() > 0;
                                    brandGivesFocusToHome =
                                            intro != null
                                                    && !intro.hasFocusable()
                                                    && !intro.isClickable();
                                }
                                if (host.startupContentAt != 0) {
                                    decor.getViewTreeObserver().removeOnPreDrawListener(this);
                                    ready.countDown();
                                }
                                return true;
                            }
                        });
    }

    @Override
    public void onStart() {
        JSONObject result = new JSONObject();
        try {
            Context ctx = getTargetContext();
            long requested = SystemClock.elapsedRealtime();
            ctx.startActivity(
                    new Intent(ctx, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            if (!ready.await(60, TimeUnit.SECONDS))
                throw new AssertionError("No interactive entry screen");
            MainActivity host = activity;
            result.put("request_to_activity_create_ms", host.startupCreatedAt - requested);
            result.put(
                    "activity_to_first_frame_ms", host.startupFirstFrameAt - host.startupCreatedAt);
            result.put("source_restore_read_ms", host.startupReadMs);
            result.put(
                    "activity_to_focusable_controls_ms",
                    host.startupNavigationAt - host.startupCreatedAt);
            result.put(
                    "activity_to_ready_content_ms", host.startupContentAt - host.startupCreatedAt);
            result.put("first_app_draw_has_brand", firstAppDrawHasBrand);
            result.put("brand_cannot_steal_focus", brandGivesFocusToHome);
            boolean[] finished = {false};
            runOnMainSync(
                    () -> {
                        StartupIntro.show(host); // Ready content never reopens the logo.
                        finished[0] =
                                host.layoutReady
                                        && host.startupIntro == null
                                        && !host.isFinishing()
                                        && !host.isDestroyed();
                    });
            result.put("ready_content_has_no_logo_overlay", finished[0]);
            result.put(
                    "passed",
                    firstAppDrawHasBrand
                            && brandGivesFocusToHome
                            && finished[0]
                            && host.startupFirstFrameAt >= host.startupCreatedAt
                            && host.startupNavigationAt >= host.startupFirstFrameAt
                            && host.startupContentAt >= host.startupNavigationAt);
        } catch (Throwable error) {
            try {
                result.put("passed", false).put("error", error.toString());
            } catch (Exception ignored) {
            }
        }
        Bundle status = new Bundle();
        status.putString("result", result.toString());
        sendStatus(0, status);
        finish(Activity.RESULT_OK, new Bundle());
    }
}
