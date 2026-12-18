package com.pilipala.marcomovie;

import android.app.Activity;
import android.app.Application;
import android.app.Dialog;
import android.view.Window;
import android.view.WindowManager;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.Button;

/** 仅在插屏展示期间接管关闭操作，避免返回键落到首页。 */
public final class TvInterstitialHost extends Activity implements Application.ActivityLifecycleCallbacks {
    interface Launch { void show(TvInterstitialHost host); }
    static Launch pending;
    Runnable onClose;
    private Activity adScreen;
    private Dialog controls;
    private boolean playing;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        Launch launch = pending;
        pending = null;
        if (launch == null) { finish(); return; }
        getApplication().registerActivityLifecycleCallbacks(this);
        getWindow().getDecorView().post(() -> {
            if (!isFinishing()) launch.show(this);
        });
    }

    void showClose() {
        playing = true;
        getWindow().getDecorView().post(() -> {
            Activity owner = adScreen == null ? this : adScreen;
            if (isFinishing() || owner.isFinishing() || controls != null) return;
            Button button = new Button(owner);
            float dp = owner.getResources().getDisplayMetrics().density;
            button.setText("×  关闭广告");
            button.setTextSize(14);
            button.setTextColor(0xfff7f9ff);
            button.setPadding(0, 0, 0, 0);
            android.graphics.drawable.GradientDrawable pill = new android.graphics.drawable.GradientDrawable();
            pill.setCornerRadius(22 * dp);
            pill.setColor(0xee202633);
            pill.setStroke(Math.round(2 * dp), 0xffcbd8ee);
            button.setBackground(pill);
            button.setOnClickListener(v -> onBackPressed());
            button.setFocusableInTouchMode(true);
            controls = new Dialog(owner, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen);
            controls.setContentView(button);
            controls.setOnCancelListener(dialog -> onBackPressed());
            Window window = controls.getWindow();
            window.getDecorView().setTag("app-dialog");
            window.addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL);
            controls.show();
            WindowManager.LayoutParams layout = window.getAttributes();
            layout.gravity = Gravity.TOP | Gravity.RIGHT;
            layout.x = layout.y = Math.round(20 * dp);
            layout.width = Math.round(116 * dp);
            layout.height = Math.round(42 * dp);
            window.setAttributes(layout);
            button.requestFocus();
        });
    }

    @Override public void onBackPressed() {
        if (onClose != null) onClose.run();
        else finish();
    }

    private void removeControls() {
        if (controls == null) return;
        controls.setOnCancelListener(null);
        controls.dismiss();
        controls = null;
    }

    void dismissAd() {
        getApplication().unregisterActivityLifecycleCallbacks(this);
        removeControls();
        if (adScreen != null && !adScreen.isFinishing()) adScreen.finish();
        finish();
    }

    public void onActivityCreated(Activity screen, Bundle state) {
        if (adScreen != null || screen.getTaskId() != getTaskId()) return;
        String name = screen.getClass().getName();
        if (!name.contains("Interstitial") && !name.contains("FullScreen")) return;
        adScreen = screen;
        removeControls();
    }
    public void onActivityResumed(Activity screen) {
        if (screen == adScreen && playing) showClose();
    }
    public void onActivityDestroyed(Activity screen) {
        if (screen == adScreen) onBackPressed();
    }
    public void onActivityStarted(Activity screen) {}
    public void onActivityStopped(Activity screen) {}
    public void onActivityPaused(Activity screen) {}
    public void onActivitySaveInstanceState(Activity screen, Bundle state) {}
}
