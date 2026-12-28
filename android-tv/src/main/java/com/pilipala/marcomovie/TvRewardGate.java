package com.pilipala.marcomovie;

import android.content.ActivityNotFoundException;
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
    private boolean canScan, canDirect;
    private String directItems;
    private boolean dailyFull;
    private volatile boolean sessionReady, skipAfterCreate;
    private AppDialog dialog;
    private CmsAccountSession account;

    TvRewardGate(MainActivity activity) { this.activity = activity; }

    /** 在账号队列恢复登录，再按当前账号的广告策略和权益决定是否播放 */
    void before(Cms.Site site, Cms.Video video, Cms.Episode episode, Runnable play) {
        CmsAccountSession session = CmsAccountScreen.session(activity);
        if (session == null || activity.privateMode) { play.run(); return; }
        String owner = session.displayProfile() == null ? "" : session.displayProfile().id;
        String episodeKey = "\n" + site.key + "\n" + video.id + "\n" + episode.name;
        if ((owner + episodeKey).equals(admittedEpisode)) { play.run(); return; }
        if (continuation != null && !current()) cancel();
        if (continuation != null) return;
        account = session;
        pendingMember = owner;
        pendingEpisode = null;
        continuation = play;
        generation = activity.generation;
        // 网络慢时告诉用户本次点击已生效，快速通过或已经离开详情页时不显示。
        activity.ui.postDelayed(() -> {
            if (continuation == play && pendingEpisode == null && generation == activity.generation && !activity.isDestroyed())
                activity.toast("正在确认会员状态，请稍候");
        }, 2000);
        CmsAccountSession.enqueue(() -> {
            try {
                // 与启动任务串行，首次注册回包丢失时用原账号补登录，不等定时重试。
                boolean loginUnavailable = false;
                if (!session.hasSession()) {
                    try { session.restoreOrRegister(); }
                    catch (IOException unavailable) { loginUnavailable = true; }
                }
                // 登录恢复后再获取广告位，避免套用游客策略。关闭激励时沿用原放行规则。
                JSONObject ads = session.adConfig();
                JSONObject types = ads.optJSONObject("typeEnabled");
                boolean enabled = ads.optBoolean("adsEnabled", true) && types != null && types.optBoolean("reward");
                org.json.JSONArray items = enabled ? ads.optJSONArray("items") : null;
                boolean scan = false, direct = false;
                org.json.JSONArray candidates = new org.json.JSONArray();
                for (int i = 0; items != null && i < items.length(); i++) {
                    JSONObject item = items.optJSONObject(i);
                    if (item == null || item.optInt("adType") != 4) continue;
                    scan |= "wechat".equalsIgnoreCase(item.optString("provider"));
                    if ("apexadx".equalsIgnoreCase(item.optString("provider"))) {
                        direct = true;
                        candidates.put(item);
                    }
                }
                final boolean scanEnabled = scan, directEnabled = direct;
                final boolean retryLogin = loginUnavailable;
                JSONObject quota = (scan || direct) && session.hasSession()
                        ? session.rewardRequest("GET", "quota", null) : null;
                String resolved = session.displayProfile() == null ? "" : session.displayProfile().id;
                activity.ui.post(() -> {
                    if (continuation != play) return;
                    // 点击早于启动登录时补齐账号和续播键。已有账号发生切换仍由 current 拦截。
                    if (owner.isEmpty()) pendingMember = resolved;
                    if (!current()) { cancel(); return; }
                    pendingEpisode = pendingMember + episodeKey;
                    canScan = scanEnabled;
                    canDirect = directEnabled;
                    if (!canScan && !canDirect) { admit(); return; }
                    if (quota == null) {
                        // 网络故障保留原账号，主动退出者自行选择是否重新登录。
                        if (retryLogin) { fail("自动登录暂时失败，请重新播放"); return; }
                        dialog = new AppDialog.Builder(activity).setTitle("登录后继续播放")
                                .setMessage("当前账号已退出，请登录星汇账号")
                                .setPositiveButton("前往登录", (d, w) -> { cancel(); CmsAccountScreen.open(activity); })
                                .setNegativeButton("退出播放", (d, w) -> cancel())
                                .setOnCancelListener(d -> cancel()).show();
                        return;
                    }
                    if (quota.optBoolean("isMember")) { admit(); return; }
                    if (!quota.optBoolean("configured")) { fail("激励领取规则尚未配置，请稍后重试"); return; }
                    // 同一次播放只读一次配置和额度，广告页仍由服务端校验广告位和发奖资格。
                    directItems = candidates.toString();
                    dailyFull = quota.optInt("dailyRemaining", -1) == 0;
                    chooseChannel();
                });
            } catch (IOException unavailable) {
                activity.ui.post(() -> {
                    if (continuation != play) return;
                    if (generation != activity.generation || activity.isDestroyed()) { cancel(); return; }
                    if (unavailable instanceof java.net.SocketTimeoutException) {
                        fail("播放前检查超时，请重试");
                        return;
                    }
                    fail("暂时无法确认会员状态，请重试");
                });
            }
        });
    }

    /** 支持直看的设备优先启动 TV 激励，其他设备保留扫码提示 */
    private void chooseChannel() {
        if (!current()) { cancel(); return; }
        // 两个广告位独立配置，启动直看不依赖微信渠道。
        if (canDirect && android.os.Build.VERSION.SDK_INT >= 26) {
            Intent intent = new Intent().setClassName(activity, "com.pilipala.marcomovie.TvAdPreview")
                    .putExtra("slot", 0).putExtra("playbackReward", true)
                    .putExtra("rewardItems", directItems).putExtra("dailyFull", dailyFull)
                    .putExtra("rewardOwner", pendingMember);
            // 新系统也能安装扫码包，显式 Intent 需向包管理器核实直看页是否实际存在。
            if (activity.getPackageManager().resolveActivity(intent, 0) != null) {
                try {
                    activity.startActivityForResult(intent, DIRECT_REQUEST);
                } catch (ActivityNotFoundException | SecurityException unavailable) {
                    fallbackToScan();
                }
                return;
            }
        }
        if (!canScan) { fail("扫码广告尚未配置，请联系管理员"); return; }
        dialog = new AppDialog.Builder(activity).setTitle("观看广告领取会员时长")
                .setMessage("会员时长已结束，领取后继续播放")
                .setPositiveButton("星汇助手扫码", (d, w) -> openCode())
                .setNegativeButton("退出播放", (d, w) -> cancel())
                .setOnCancelListener(d -> cancel()).show();
    }

    /** 直看失败时有扫码位才转扫码，缺少兜底渠道时等待用户选择 */
    private void fallbackToScan() {
        if (canScan) {
            activity.toast("TV 广告暂不可用，已转为星汇助手扫码");
            openCode();
            return;
        }
        // 未展示广告不等于用户主动跳过，不能自动扣次或放行。
        dialog = new AppDialog.Builder(activity).setTitle("TV 广告暂不可用")
                .setMessage("暂时无法扫码观看，请重试 TV 广告或退出播放")
                .setPositiveButton("重试直看", (d, w) -> chooseChannel())
                .setNegativeButton("退出播放", (d, w) -> cancel())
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

    /** 返回提醒只展示额度，点击确认成功后才扣次并恢复播放 */
    private void confirmSkip() {
        CmsAccountSession.enqueue(() -> {
            try {
                JSONObject quota = account.rewardRequest("GET", "quota", null);
                int remaining = quota.optInt("monthlyRemaining");
                activity.ui.post(() -> {
                    if (!current()) { cancel(); return; }
                    // 日领取已满时继续直看会再次回到本提示，仅保留可用的月跳过与退出。
                    dailyFull = quota.optInt("dailyRemaining", -1) == 0;
                    AppDialog.Builder builder = new AppDialog.Builder(activity).setTitle("当前是否不方便观看广告？")
                            .setMessage((dailyFull ? "今日领取次数已用完。" : "") +
                                    (remaining > 0 ? "确认后消耗 1 次跳过机会，本月剩余 " + remaining + " 次" : "本月跳过次数已用完"))
                            .setNegativeButton("退出播放", (d, w) -> cancel())
                            .setOnCancelListener(d -> cancel());
                    if (!dailyFull) builder.setNeutralButton("继续观看", (d, w) -> {
                        // 兜底扫码后继续使用原会话，避免重新进入刚刚失败的直看。
                        if (sessionReady) openCode();
                        else { requestId = null; chooseChannel(); }
                    });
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

    /** 直看成功只放行原账号的当前分集，扫码和主动跳过仍按服务端回执处理 */
    void onResult(int result, Intent data) {
        if (!current()) { cancel(); return; }
        if (result != android.app.Activity.RESULT_OK || data == null) { cancel(); return; }
        // 兼容旧广告页返回的到账结果，SDK 观看成功本身不授予会员权益。
        if (data.getBooleanExtra("rewardWatched", false) || data.getBooleanExtra("rewardGranted", false)) {
            admit();
        } else if (data.getBooleanExtra("scanFallback", false)) {
            // 失败不属于主动跳过；保留原请求号，由服务端复用奖励记录，不扣月次数。
            requestId = data.getStringExtra("rewardRequestId");
            fallbackToScan();
        } else if (data.hasExtra("skipRequestId")) {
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

    /** 退出时清理渠道状态并停止可见页面的轮询 */
    private void cancel() {
        continuation = null;
        directItems = null;
        requestId = null;
        sessionReady = false;
        if (dialog != null) dialog.dismiss();
        dialog = null;
    }
}
