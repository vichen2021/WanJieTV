package com.pilipala.wjcms;

import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import java.io.IOException;
import java.util.UUID;
import org.json.JSONObject;

/** The Standard Android account page owns the poll loop for its visible lifetime. */
public final class RewardVideoView extends LinearLayout {
    private final RewardVideo api;
    private final boolean tv;
    private final Runnable refresh;
    private final SharedPreferences prefs;
    private final String key;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable poll = this::query;
    private final Button button;
    private final TextView note;
    private final ImageView code;
    private String entry = "";
    private String imageAddress = "";
    private boolean loading, mounted, openAfterCreate;
    private long offeredMinutes;
    private long expires;

    public RewardVideoView(Context context, CmsAccountSession account, String member,
            String platform, String origin, Runnable refresh) {
        super(context);
        this.refresh = refresh;
        this.tv = platform.equals("android-tv");
        this.api = new RewardVideo(account, member, platform);
        key = origin + "|" + platform + "|" + member;
        prefs = context.getSharedPreferences("cms_reward_video", Context.MODE_PRIVATE);
        setOrientation(VERTICAL);
        note = new TextView(context);
        note.setTextColor(0xffffffff);
        button = new Button(context);
        code = new ImageView(context);
        code.setContentDescription("微信小程序码");
        int size = Math.round(224 * getResources().getDisplayMetrics().density);
        addView(note);
        addView(button);
        addView(code, new LayoutParams(size, size));
        button.setVisibility(GONE);
        code.setVisibility(GONE);
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        mounted = true;
        query();
    }

    @Override protected void onDetachedFromWindow() {
        mounted = false;
        openAfterCreate = false;
        main.removeCallbacks(poll);
        super.onDetachedFromWindow();
    }

    @Override protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        if (main == null) return;
        if (visibility != View.VISIBLE) openAfterCreate = false;
        main.removeCallbacks(poll);
        if (visibility == View.VISIBLE && mounted) query();
    }

    private boolean active() {
        return mounted && getWindowVisibility() == View.VISIBLE
                && api.member.equals(api.account.verifiedMemberId());
    }

    private void action(String text, Runnable listener) {
        button.setText(text);
        button.setOnClickListener(v -> {
            if (active()) listener.run();
        });
        button.setVisibility(VISIBLE);
    }

    private void query() {
        if (!active() || loading) return;
        main.removeCallbacks(poll);
        String saved = prefs.getString(key, "");
        boolean creating = saved.startsWith("+");
        String id = creating ? saved.substring(1) : saved;
        loading = true;
        CmsAccountSession.enqueue(() -> {
            try {
                long queriedAt = System.currentTimeMillis();
                JSONObject row = api.fetch(id, creating);
                main.post(() -> {
                    loading = false;
                    if (!active()) return;
                    if (!saved.equals(prefs.getString(key, ""))) {
                        query();
                        return;
                    }
                    if (id.isEmpty()) offer(row);
                    else session(id, row, queriedAt);
                });
            } catch (IOException failure) {
                main.post(() -> {
                    loading = false;
                    if (!active()) {
                        if (mounted && api.account.verifiedMemberId().isEmpty()) refresh.run();
                        return;
                    }
                    if (creating && failure instanceof CmsAccountClient.Failure
                            && ((CmsAccountClient.Failure) failure).rejected) {
                        finish("当前无法领取，请稍后重试", false);
                        return;
                    }
                    note.setVisibility(VISIBLE);
                    note.setText(id.isEmpty() ? "暂时无法读取视频奖励" : "暂时无法确认领取结果");
                    action("重新查询", this::query);
                    if (!id.isEmpty()) main.postDelayed(poll, 3000);
                });
            }
        });
    }

    private void offer(JSONObject row) {
        long minutes = row.optLong("rewardMinutes", 0);
        if (row.optBoolean("available") && minutes > 0) {
            note.setVisibility(GONE);
            action("看视频领" + RewardVideo.duration(minutes) + "会员", () -> {
                note.setVisibility(VISIBLE);
                if (!prefs.edit().putString(key, "+" + UUID.randomUUID()).commit()) {
                    note.setText("无法保存领取记录，请重试");
                    return;
                }
                offeredMinutes = minutes;
                openAfterCreate = true;
                button.setVisibility(GONE);
                note.setText("正在准备微信入口…");
                query();
            });
        } else {
            button.setVisibility(GONE);
            note.setVisibility(GONE);
        }
    }

    private void session(String id, JSONObject row, long queriedAt) {
        note.setVisibility(VISIBLE);
        String status = row.optString("status");
        if ("completed".equals(status)) {
            finish(RewardVideo.duration(row.optLong("rewardMinutes")) + "会员时长已到账", true);
            return;
        }
        if ("canceled".equals(status) || "cancelled".equals(status)
                || "failed".equals(status) || "expired".equals(status)) {
            finish("expired".equals(status) ? "本次领取已过期" :
                    ("failed".equals(status) ? "本次观看失败" : "已取消本次观看"), false);
            return;
        }
        entry = RewardVideo.https(row.optString("entryUrl"));
        // Creation can take more than one request. Re-POST the same id until an entry exists.
        if (!entry.isEmpty() && !id.equals(prefs.getString(key, "")))
            prefs.edit().putString(key, id).commit();
        expires = RewardVideo.expiry(row.optString("expiresAt"));
        long remaining = expires - System.currentTimeMillis();
        if (expires > 0 && remaining <= 0) {
            note.setText("观看时间已结束，等待确认领取结果");
            code.setVisibility(GONE);
            action("查询领取结果", this::query);
            if (queriedAt < expires) main.post(poll);
            return;
        }
        long minutes = row.optLong("rewardMinutes", 0);
        String duration = RewardVideo.duration(minutes);
        String instructions = entry.isEmpty() ? "正在等待微信入口…" :
                (tv ? "用微信扫描小程序码，观看完整视频" : "在微信中观看完整视频，返回后查看领取结果");
        note.setText("本次奖励为" + duration + "会员时长。" + instructions);
        if (entry.isEmpty()) {
            button.setVisibility(GONE);
            code.setVisibility(GONE);
            imageAddress = "";
        } else if (tv) {
            button.setVisibility(GONE);
            showCode(entry);
        } else {
            action("打开微信观看，领" + duration + "会员", this::openWeChat);
            if (openAfterCreate) {
                openAfterCreate = false;
                if (minutes > 0 && minutes == offeredMinutes) openWeChat();
            }
        }
        main.postDelayed(poll, expires > 0 ? Math.min(3000, remaining) : 3000);
    }

    private void openWeChat() {
        try {
            getContext().startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(entry)));
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            note.setText("无法打开微信链接，请检查微信和浏览器后重试");
        }
    }

    private void showCode(String address) {
        if (address.equals(imageAddress)) return;
        imageAddress = address;
        code.setVisibility(GONE);
        new Thread(() -> {
            Bitmap image = RewardVideoCode.load(address);
            main.post(() -> {
                if (!active() || !entry.equals(address) || (expires > 0 && expires <= System.currentTimeMillis())) {
                    if (address.equals(imageAddress)) imageAddress = "";
                    return;
                }
                if (image == null) {
                    imageAddress = "";
                    note.append("。小程序码加载失败，正在重试");
                } else {
                    code.setImageBitmap(image);
                    code.setVisibility(VISIBLE);
                }
            });
        }, "reward-mini-program-code").start();
    }

    private void finish(String message, boolean granted) {
        prefs.edit().remove(key).commit();
        openAfterCreate = false;
        entry = imageAddress = "";
        button.setVisibility(GONE);
        code.setVisibility(GONE);
        Toast.makeText(getContext(), message, Toast.LENGTH_LONG).show();
        if (granted) refresh.run();
        else query();
    }
}
