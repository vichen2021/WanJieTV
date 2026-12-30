package com.pilipala.marcomovie;

import android.app.Activity;
import android.app.Application;
import android.app.Dialog;
import android.view.Window;
import android.view.WindowManager;
import android.os.Bundle;
import android.os.CountDownTimer;
import android.os.SystemClock;
import android.view.Gravity;
import android.widget.Button;

/** 仅在插屏展示期间接管关闭操作，避免返回键落到首页。 */
public final class TvInterstitialHost extends Activity implements Application.ActivityLifecycleCallbacks {
    interface Launch { void show(TvInterstitialHost host); }
    static Launch pending;
    Runnable onClose;
    private Activity adScreen;
    private Dialog controls;
    private long closeAt;
    private CountDownTimer countdown;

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

    /** 从插屏开始播放起倒计时三秒，广告切换窗口时沿用原截止时间 */
    void showClose() {
        if (closeAt == 0) closeAt = SystemClock.elapsedRealtime() + 3000;
        getWindow().getDecorView().post(() -> {
            Activity owner = adScreen == null ? this : adScreen;
            if (isFinishing() || owner.isFinishing() || controls != null) return;
            Button button = new Button(owner);
            float dp = owner.getResources().getDisplayMetrics().density;
            button.setText("关闭 3秒");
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
            // 倒计时只改按钮文字，期间仍允许点击、遥控确认和返回键关闭。
            countdown = new CountDownTimer(closeAt - SystemClock.elapsedRealtime(), 1000) {
                /** 剩余不足一秒时显示一秒 */
                @Override public void onTick(long remaining) {
                    button.setText("关闭 " + ((remaining + 999) / 1000) + "秒");
                }

                /** 与手动关闭共用已有的关闭上报和资源释放流程 */
                @Override public void onFinish() { onBackPressed(); }
            };
            countdown.start();
        });
    }

    @Override public void onBackPressed() {
        if (onClose != null) onClose.run();
        else finish();
    }

    /** 移除当前窗口按钮时同步停止计时，避免重复关闭 */
    private void removeControls() {
        if (controls == null) return;
        if (countdown != null) countdown.cancel();
        countdown = null;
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
    /** SDK 独立广告页恢复后接续当前倒计时 */
    public void onActivityResumed(Activity screen) {
        if (screen == adScreen && closeAt != 0) showClose();
    }
    public void onActivityDestroyed(Activity screen) {
        if (screen == adScreen) onBackPressed();
    }
    public void onActivityStarted(Activity screen) {}
    public void onActivityStopped(Activity screen) {}
    public void onActivityPaused(Activity screen) {}
    public void onActivitySaveInstanceState(Activity screen, Bundle state) {}
}
