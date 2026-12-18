package com.pilipala.marcomovie;

import android.app.Activity;
import com.pilipala.wjcms.CmsNoticeConfig;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/** 仅在广告测试包中提供遥控器联调入口 */
public final class TvAdsActivity extends Activity {
    private static final String[] LABELS = {"激励视频", "开屏", "插屏", "信息流", "Banner", "返回开发者选项"};
    private TextView status;

    /** 保留返回开发者选项的独立路径，未选广告时不主动初始化 Apex */
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        // 覆盖安装后，旧联调包的启动任务仍可能被系统恢复。
        if (isTaskRoot() || !getIntent().getBooleanExtra("fromDeveloperOptions", false)) {
            finish();
            return;
        }
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setGravity(Gravity.CENTER);
        page.setBackgroundColor(0xff101522);
        setContentView(page);
        TextView title = new TextView(this);
        title.setText("星汇影视   /   广告联调");
        title.setTextSize(30);
        title.setTextColor(Color.WHITE);
        page.addView(title, -2, -2);
        status = new TextView(this);
        String logging = CmsNoticeConfig.origin(this).isEmpty() ? "未配置 CMS 网关" : "错误将尝试上报 CMS";
        status.setText("SDK 调试已开 · 自动登录 · " + logging);
        status.setTextColor(0xffaabbd2);
        status.setTextSize(16);
        status.setGravity(Gravity.CENTER);
        page.addView(status, -1, dp(56));

        android.widget.CheckBox personalized = new android.widget.CheckBox(this);
        personalized.setText("允许本次联调使用个性化广告推荐");
        personalized.setTextColor(Color.WHITE);
        page.addView(personalized, -2, -2);

        // 一行三个按钮，焦点可按遥控器方向键自然移动。
        LinearLayout row = null;
        for (int i = 0; i < LABELS.length; i++) {
            if (i % 3 == 0) {
                row = new LinearLayout(this);
                page.addView(row, -2, -2);
            }
            Button button = new Button(this);
            button.setText(LABELS[i]);
            button.setAllCaps(false);
            button.setTextSize(20);
            button.setTextColor(Color.WHITE);
            GradientDrawable background = new GradientDrawable();
            background.setCornerRadius(dp(12));
            background.setColor(0xff243047);
            button.setBackground(background);
            button.setOnFocusChangeListener((v, focused) ->
                    background.setColor(focused ? 0xff2469d6 : 0xff243047));
            // 返回设置不经过广告预览，广告请求的返回结果只用于显示。
            final int slot = i;
            button.setOnClickListener(v -> {
                if (slot == LABELS.length - 1) finish();
                else startActivityForResult(new Intent(this, TvAdPreview.class).putExtra("slot", slot)
                        .putExtra("personalized", personalized.isChecked()), slot);
            });
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(dp(196), dp(84));
            params.setMargins(dp(7), dp(7), dp(7), dp(7));
            row.addView(button, params);
            if (i == 0) button.requestFocus();
        }
    }

    /** 使用电视显示密度计算控件尺寸 */
    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    /** 显示上一次测试结果，不记录广告交易号或账号信息 */
    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        String message = result == RESULT_OK ? data.getStringExtra("result") : "已取消";
        status.setText(LABELS[request] + "  /  " + message);
    }
}
