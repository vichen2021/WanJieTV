package com.pilipala.marcomovie;

import android.content.Intent;
import android.graphics.BitmapFactory;
import android.util.Base64;
import android.widget.ImageView;
import com.pilipala.wjcms.CmsAccountSession;
import java.io.IOException;
import java.util.UUID;
import org.json.JSONObject;

/** 正式播放前的激励入口；同一集恢复播放不因中途到期插入广告。 */
final class TvRewardGate {
    static final int DIRECT_REQUEST = 7314;
    private final MainActivity activity;
    private String admittedEpisode = "";
    private Runnable continuation;
    private String pendingEpisode;
    private String pendingMember;
    private String requestId;
    private int generation;
    private boolean checking;
    private boolean canScan, canDirect;
    private volatile boolean sessionReady, skipAfterCreate;
    private AppDialog dialog;
    private CmsAccountSession account;

    TvRewardGate(MainActivity activity) { this.activity = activity; }

    /** 每个新分集从服务端读取当前会员与广告策略，续播复用本集通过结果。 */
    void before(Cms.Site site, Cms.Video video, Cms.Episode episode, Runnable play) {
        account = CmsAccountScreen.session(activity);
        String owner = account != null && account.displayProfile() != null ? account.displayProfile().id : "";
        String key = owner + "\n" + site.key + "\n" + video.id + "\n" + episode.name;
        if (key.equals(admittedEpisode)) { play.run(); return; }
        if (continuation != null && !current()) cancel();
        if (checking || continuation != null) return;
        account = CmsAccountScreen.session(activity);
        if (account == null || activity.privateMode) { play.run(); return; }
        pendingEpisode = key;
        pendingMember = owner;
        continuation = play;
        generation = activity.generation;
        checking = true;
        CmsAccountSession.enqueue(() -> {
            try {
                JSONObject ads = account.adConfig();
                JSONObject types = ads.optJSONObject("typeEnabled");
                if (!ads.optBoolean("adsEnabled", true) || types == null || !types.optBoolean("reward")) {
                    activity.ui.post(this::admit); return;
                }
                canScan = false;
                canDirect = false;
                org.json.JSONArray items = ads.optJSONArray("items");
                for (int i = 0; items != null && i < items.length(); i++) {
                    JSONObject item = items.optJSONObject(i);
                    if (item == null || item.optInt("adType") != 4) continue;
                    canScan |= "wechat".equalsIgnoreCase(item.optString("provider"));
                    canDirect |= "apexadx".equalsIgnoreCase(item.optString("provider"));
                }
                if (!canScan && !canDirect) { activity.ui.post(this::admit); return; }
                // 后台广告位控制渠道；扫码版不包含 SDK，不能显示无法启动的直看按钮。
                canDirect &= android.os.Build.VERSION.SDK_INT >= 26 && new Intent().setClassName(activity,
                        "com.pilipala.marcomovie.TvAdPreview").resolveActivity(activity.getPackageManager()) != null;
                if (!account.hasSession()) {
                    activity.ui.post(() -> { cancel(); CmsAccountScreen.open(activity); }); return;
                }
                JSONObject quota = account.rewardRequest("GET", "quota", null);
                activity.ui.post(() -> {
                    checking = false;
                    if (!current()) { cancel(); return; }
                    if (quota.optBoolean("isMember")) { admit(); return; }
                    if (!quota.optBoolean("configured")) { fail("激励领取规则尚未配置，请稍后重试"); return; }
                    chooseChannel();
                });
            } catch (IOException unavailable) {
                activity.ui.post(() -> fail("暂时无法确认会员状态，请重试"));
            }
        });
    }

    /** 复用电视端统一弹窗，由用户选择自有小程序或直接观看。 */
    private void chooseChannel() {
        if (!current()) { cancel(); return; }
        // 扫码既服务旧设备也是直看失败的兜底，缺少后台扫码位时不可直接放行。
        if (!canScan) { fail("扫码广告尚未配置，请联系管理员"); return; }
        AppDialog.Builder builder = new AppDialog.Builder(activity).setTitle("观看广告领取会员时长")
                .setMessage("会员时长已结束，领取后继续播放");
        if (canScan) builder.setPositiveButton("星汇助手扫码", (d, w) -> openCode());
        if (canDirect) builder.setNeutralButton("TV 观看激励广告", (d, w) -> {
                    Intent intent = new Intent().setClassName(activity, "com.pilipala.marcomovie.TvAdPreview")
                            .putExtra("slot", 0).putExtra("playbackReward", true);
                    if (intent.resolveActivity(activity.getPackageManager()) == null) {
                        openCode(); return;
                    }
                    activity.startActivityForResult(intent, DIRECT_REQUEST);
                });
        dialog = builder.setNegativeButton("退出播放", (d, w) -> cancel())
                .setOnCancelListener(d -> cancel()).show();
    }

    /** 创建一次短期会话；二维码生成失败时保留同一会话供重试或月额度跳过。 */
    private void openCode() {
        if (requestId == null) requestId = UUID.randomUUID().toString();
        final String creatingId = requestId;
        sessionReady = false;
        skipAfterCreate = false;
        dialog = new AppDialog.Builder(activity).setTitle("正在准备星汇助手二维码")
                .setMessage("请稍候")
                .setNegativeButton("不方便观看", (d, w) -> returnFromCode())
                .setOnCancelListener(d -> returnFromCode()).show();
        CmsAccountSession.enqueue(() -> {
            try {
                JSONObject created = account.rewardRequest("POST", "xinghui/sessions",
                        new JSONObject().put("requestId", creatingId).put("platform", "android-tv"));
                // 直看验奖可能先于扫码兜底到达，同一会话已经到账就继续播放。
                if ("completed".equals(created.optString("status"))) {
                    account.rewardGranted(); activity.ui.post(this::admit); return;
                }
                sessionReady = true;
                if (skipAfterCreate) { activity.ui.post(this::confirmSkip); return; }
                JSONObject code = account.rewardRequest("GET", "xinghui/sessions/" + creatingId + "/code", null);
                byte[] bytes = Base64.decode(code.optString("imageBase64"), Base64.DEFAULT);
                activity.ui.post(() -> {
                    if (!current()) { cancel(); return; }
                    if (skipAfterCreate) return;
                    if (dialog != null) dialog.dismiss();
                    ImageView image = new ImageView(activity);
                    image.setImageBitmap(BitmapFactory.decodeByteArray(bytes, 0, bytes.length));
                    image.setAdjustViewBounds(true);
                    dialog = new AppDialog.Builder(activity).setTitle("微信扫码打开星汇助手")
                            .setMessage("领取结果会自动同步到本电视")
                            .setView(image).setNegativeButton("不方便观看", (d, w) -> confirmSkip())
                            .setOnCancelListener(d -> confirmSkip()).show();
                    poll();
                });
            } catch (IOException | org.json.JSONException | IllegalArgumentException unavailable) {
                activity.ui.post(() -> {
                    if (!current()) { cancel(); return; }
                    if (!sessionReady) { fail("领取会话创建失败，请重新发起播放"); return; }
                    if (skipAfterCreate) return;
                    if (dialog != null) dialog.dismiss();
                    dialog = new AppDialog.Builder(activity).setTitle("二维码暂时无法加载")
                            .setMessage("可以重试，或使用本月跳过次数")
                            .setPositiveButton("重试", (d, w) -> openCode())
                            .setNegativeButton("不方便观看", (d, w) -> confirmSkip())
                            .setOnCancelListener(d -> cancel()).show();
                });
            }
        });
    }

    /** 准备二维码期间返回也提示跳过，等待原会话建立后才允许扣次。 */
    private void returnFromCode() {
        skipAfterCreate = true;
        if (sessionReady) confirmSkip();
    }

    /** 仅二维码页面可见时查询原会话，不常驻后台轮询。 */
    private void poll() {
        if (!current()) { cancel(); return; }
        if (dialog == null || !dialog.isShowing()) return;
        final AppDialog observed = dialog;
        CmsAccountSession.enqueue(() -> {
            try {
                JSONObject result = account.rewardRequest("GET", "xinghui/sessions/" + requestId, null);
                if ("completed".equals(result.optString("status"))) {
                    account.rewardGranted(); activity.ui.post(this::admit); return;
                }
                if ("expired".equals(result.optString("status"))) {
                    activity.ui.post(() -> fail("二维码已过期，请重新发起播放")); return;
                }
            } catch (IOException unavailable) {
                // 轮询失败不发奖、不放行，页面仍允许主动重试或退出。
            }
            activity.ui.postDelayed(() -> { if (dialog == observed) poll(); }, 2000);
        });
    }

    /** 返回提醒只展示额度，点击确认成功后才扣次并恢复播放。 */
    private void confirmSkip() {
        CmsAccountSession.enqueue(() -> {
            try {
                int remaining = account.rewardRequest("GET", "quota", null).optInt("monthlyRemaining");
                activity.ui.post(() -> {
                    if (!current()) { cancel(); return; }
                    AppDialog.Builder builder = new AppDialog.Builder(activity).setTitle("当前是否不方便观看广告？")
                            .setMessage(remaining > 0 ? "确认后消耗 1 次跳过机会，本月剩余 " + remaining + " 次" : "本月跳过次数已用完")
                            .setNegativeButton("退出播放", (d, w) -> cancel())
                            .setNeutralButton("继续观看", (d, w) -> { requestId = null; chooseChannel(); })
                            .setOnCancelListener(d -> cancel());
                    if (remaining > 0) builder.setPositiveButton("确认跳过", (d, w) -> skip());
                    dialog = builder.show();
                });
            } catch (IOException unavailable) { activity.ui.post(() -> fail("无法读取剩余次数，请重试")); }
        });
    }

    /** 跳过与发奖使用原请求号，客户端不指定时长。 */
    private void skip() {
        CmsAccountSession.enqueue(() -> {
            try {
                JSONObject result = account.rewardRequest("POST", "sessions/" + requestId + "/skip", new JSONObject());
                if (!"completed".equals(result.optString("status"))) throw new IOException();
                account.rewardGranted();
                activity.ui.post(this::admit);
            } catch (IOException unavailable) { activity.ui.post(() -> fail("跳过未成功，请检查剩余次数后重试")); }
        });
    }

    /** 直看页面仅在服务端确认到账后返回通过标记。 */
    void onResult(int result, Intent data) {
        if (!current()) { cancel(); return; }
        if (result == android.app.Activity.RESULT_OK && data != null && data.getBooleanExtra("rewardGranted", false)) admit();
        else if (result == android.app.Activity.RESULT_OK && data != null && data.getBooleanExtra("scanFallback", false)) {
            // 失败不属于主动跳过；保留原请求号，由服务端复用奖励记录，不扣月次数。
            requestId = data.getStringExtra("rewardRequestId");
            activity.toast("TV 广告暂不可用，已转为星汇助手扫码");
            openCode();
        }
        else if (result == android.app.Activity.RESULT_OK && data != null && data.hasExtra("skipRequestId")) {
            requestId = data.getStringExtra("skipRequestId");
            confirmSkip();
        } else cancel();
    }

    /** 账号切换或退出详情后，不恢复前一账号和前一页面的播放任务。 */
    private boolean current() {
        String owner = account != null && account.displayProfile() != null ? account.displayProfile().id : "";
        return continuation != null && generation == activity.generation && !activity.isDestroyed() && owner.equals(pendingMember);
    }

    /** 放行只对应当前分集，不影响下一集的实时权益检查。 */
    private void admit() {
        if (!current()) { cancel(); return; }
        Runnable play = continuation;
        admittedEpisode = pendingEpisode;
        cancel();
        play.run();
    }

    private void fail(String message) { cancel(); activity.toast(message); }

    /** 退出不发奖、不扣次，并停止可见页面的轮询。 */
    private void cancel() {
        continuation = null;
        requestId = null;
        checking = false;
        if (dialog != null) dialog.dismiss();
        dialog = null;
    }
}
