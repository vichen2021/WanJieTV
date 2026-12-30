package com.pilipala.marcomovie;

import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.util.Base64;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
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
    private volatile String requestId;
    private int generation;
    private boolean canScan, canDirect;
    private String directItems;
    private boolean dailyFull;
    private boolean sessionReady;
    private boolean scanned;
    private volatile boolean skipAfterCreate;
    private AppDialog dialog;
    private BrandLogoLoaderView loading;
    private CmsAccountSession account;

    TvRewardGate(MainActivity activity) { this.activity = activity; }

    /** 播放前检查和直看页共用居中的银光掠影，不抢遥控器焦点 */
    static BrandLogoLoaderView showLoading(FrameLayout parent) {
        BrandLogoLoaderView logo = new BrandLogoLoaderView(parent.getContext());
        // 定稿四周留有星芒空间，72dp 画布中的星形主体约为 38dp。
        int size = Math.round(BrandLogoLoaderView.SIZE_DP * parent.getResources().getDisplayMetrics().density);
        parent.addView(logo, new FrameLayout.LayoutParams(size, size, Gravity.CENTER));
        return logo;
    }

    /** 检查结束或离页时，从原页面移除等待动画 */
    private void clearLoading() {
        if (loading == null) return;
        if (loading.getParent() instanceof FrameLayout) ((FrameLayout) loading.getParent()).removeView(loading);
        loading = null;
    }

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
        // 短请求不闪一下，慢请求只在当前页显示加载动画。
        activity.ui.postDelayed(() -> {
            if (continuation == play && pendingEpisode == null && generation == activity.generation && !activity.isDestroyed())
                loading = showLoading(activity.root);
        }, 250);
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
                // 扫码候选只决定入口是否可用，优先级和可领资格由服务端按账号判断。
                for (int i = 0; items != null && i < items.length(); i++) {
                    JSONObject item = items.optJSONObject(i);
                    if (item == null || item.optInt("adType") != 4) continue;
                    String provider = item.optString("provider");
                    scan |= "wechat".equalsIgnoreCase(provider) || "rocom".equalsIgnoreCase(provider);
                    if ("apexadx".equalsIgnoreCase(provider)) {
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
                    // 后续直看、扫码和登录各自接管界面，不在透明广告页下叠加第二个标志。
                    clearLoading();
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
                    .putExtra("reducedMotion", activity.reduced)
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
        // 已达日上限时仍可主动使用月额度，不引导用户观看无法领奖的广告。
        if (dailyFull) { openCode(true); return; }
        // 取码前尚未确定可用小程序，避免提前提示用户打开星汇助手。
        dialog = new AppDialog.Builder(activity).setTitle("观看广告领取会员时长")
                .setMessage("会员时长已结束，领取后继续播放")
                .setPositiveButton("微信扫码", (d, w) -> openCode(false))
                .setNegativeButton("退出播放", (d, w) -> cancel())
                .setOnCancelListener(d -> cancel()).show();
    }

    /** 直看失败时有扫码位才转扫码，缺少兜底渠道时等待用户选择 */
    private void fallbackToScan() {
        if (canScan) {
            activity.toast("TV 广告暂不可用，已转为微信扫码");
            openCode(false);
            return;
        }
        // 未展示广告不等于用户主动跳过，不能自动扣次或放行。
        dialog = new AppDialog.Builder(activity).setTitle("TV 广告暂不可用")
                .setMessage("暂时无法扫码观看，请重试 TV 广告或退出播放")
                .setPositiveButton("重试直看", (d, w) -> chooseChannel())
                .setNegativeButton("退出播放", (d, w) -> cancel())
                .setOnCancelListener(d -> cancel()).show();
    }

    /** 在同一弹窗中展示取码、扫码及等待结果，重试沿用原请求号 */
    private void openCode(boolean requestSkip) {
        if (requestId == null) requestId = UUID.randomUUID().toString();
        final String creatingId = requestId;
        sessionReady = scanned;
        // 与直看一致，月跳过必须先有领取会话，日额度耗尽不再取图和轮询。
        skipAfterCreate = dailyFull || requestSkip;
        // 复用 AppDialog 的正文和按钮，状态切换只更新文字和图片，不重开窗口或抢走遥控器焦点。
        LinearLayout body = activity.vertical();
        TextView title = activity.text(skipAfterCreate ? "正在确认领取额度" : "正在获取二维码", 22, MainActivity.WHITE);
        title.setTypeface(null, Typeface.BOLD);
        body.addView(title);
        activity.gap(body, 12);
        TextView message = activity.text("领取结果会自动同步到本电视", 15, 0xffd0d0d5);
        message.setLineSpacing(activity.dp(4), 1);
        body.addView(message);
        activity.gap(body, 10);
        // 首次测量时图片还没返回，先为它留出空间，矮屏按正文剩余高度收缩。
        FrameLayout media = new FrameLayout(activity);
        media.setMinimumHeight(activity.dp(360));
        ImageView image = new ImageView(activity);
        image.setAdjustViewBounds(true);
        media.addView(image, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER));
        BrandLogoLoaderView spinner = showLoading(media);
        body.addView(media);
        Runnable showScanned = () -> {
            title.setText("扫码成功");
            message.setText("正在获取观看结果");
            image.setImageBitmap(null);
            image.setVisibility(View.GONE);
            spinner.setVisibility(View.VISIBLE);
        };
        if (scanned) showScanned.run();
        // AppDialog 按中性、负向、正向排列，退出在左，默认焦点仍在右侧的不方便观看。
        dialog = new AppDialog.Builder(activity).setView(body).setDisableContentScroll(true)
                .setNeutralButton("退出播放", (d, w) -> cancel())
                .setNegativeButton("不方便观看", (d, w) -> returnFromCode())
                .setDefaultFocusButton(android.content.DialogInterface.BUTTON_NEGATIVE)
                .setOnCancelListener(d -> returnFromCode()).show();
        // 已扫过的会话从跳过确认页回来时直接等待，不再创建会话或重新亮码。
        if (scanned) { poll(showScanned); return; }
        CmsAccountSession.enqueue(() -> {
            if (!creatingId.equals(requestId)) return;
            try {
                JSONObject created = account.rewardRequest("POST", "xinghui/sessions",
                        new JSONObject().put("requestId", creatingId).put("platform", "android-tv")
                                .put("includeCode", !dailyFull && !skipAfterCreate).put("preferQrLink", true));
                // 直看回执可能早于创建或取码返回，已到账时无需再次展示二维码。
                if (scanEnded(creatingId, created)) return;
                boolean alreadyScanned = created.optBoolean("scanned");
                // 创建回执和返回键在同一 UI 队列交接，只能有一方打开跳过确认。
                activity.ui.post(() -> {
                    if (!creatingId.equals(requestId)) return;
                    if (!current()) { cancel(); return; }
                    sessionReady = true;
                    scanned = alreadyScanned;
                    if (skipAfterCreate) {
                        if (dialog != null) dialog.dismiss();
                        confirmSkip();
                    } else if (scanned) {
                        showScanned.run();
                        poll(showScanned);
                    }
                });
                if (alreadyScanned || skipAfterCreate || !creatingId.equals(requestId)) return;
                // 普通链接在本地出码。旧服务仍沿用 Rocom 随单图片、星汇单独取图。
                JSONObject code = created;
                if (!created.optString("qrUrl").isEmpty() || "rocom".equalsIgnoreCase(created.optString("provider"))) {
                    if (!"pending".equals(created.optString("status"))) throw new IOException("扫码会话未就绪");
                } else {
                    code = account.rewardRequest("GET", "xinghui/sessions/" + creatingId + "/code?preferQrLink=true", null);
                    if (scanEnded(creatingId, code)) return;
                    if (code.optBoolean("scanned")) {
                        activity.ui.post(() -> {
                            if (!creatingId.equals(requestId) || !current() || skipAfterCreate) return;
                            scanned = true;
                            showScanned.run();
                            poll(showScanned);
                        });
                        return;
                    }
                }
                String qrUrl = code.optString("qrUrl");
                Bitmap bitmap;
                if (!qrUrl.isEmpty()) {
                    if (!qrUrl.startsWith("https://")) throw new IOException("二维码链接无效");
                    bitmap = TvQrInputHelper.renderQrBitmap(qrUrl, 720);
                } else {
                    byte[] bytes = Base64.decode(code.optString("imageBase64"), Base64.DEFAULT);
                    bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
                    if (bitmap == null) throw new IOException("二维码图片无效");
                }
                activity.ui.post(() -> {
                    if (!creatingId.equals(requestId)) return;
                    if (!current()) { cancel(); return; }
                    if (skipAfterCreate || scanned) return;
                    title.setText("微信扫码，看广告领取会员");
                    message.setText("在手机上看完广告，会员时长自动同步到本电视");
                    spinner.setVisibility(View.GONE);
                    image.setImageBitmap(bitmap);
                    poll(showScanned);
                });
            } catch (IOException | org.json.JSONException | IllegalArgumentException | com.google.zxing.WriterException unavailable) {
                activity.ui.post(() -> {
                    if (!creatingId.equals(requestId)) return;
                    if (!current()) { cancel(); return; }
                    // 创建超时后仍以原请求号重试，只有已确认创建的会话才允许手动跳过。
                    if (sessionReady && skipAfterCreate) return;
                    if (dialog != null) dialog.dismiss();
                    AppDialog.Builder builder = new AppDialog.Builder(activity).setTitle("二维码暂时无法加载")
                            .setPositiveButton("重试", (d, w) -> openCode(requestSkip))
                            .setOnCancelListener(d -> cancel());
                    if (sessionReady) builder.setMessage("可以重试，或使用本月跳过次数")
                            .setNeutralButton("退出播放", (d, w) -> cancel())
                            .setNegativeButton("不方便观看", (d, w) -> confirmSkip());
                    else builder.setMessage("领取会话创建失败，请重试")
                            .setNegativeButton("退出播放", (d, w) -> cancel());
                    dialog = builder.show();
                });
            }
        });
    }

    /** 创建、取码、轮询共用原会话终态，只有已到账才能继续播放 */
    private boolean scanEnded(String id, JSONObject result) {
        String status = result.optString("status");
        // 正常取码只返回图片和渠道，不要求额外的状态字段。
        boolean completed = "completed".equals(status);
        if (!completed && !"expired".equals(status) && !"failed".equals(status) && !"cancelled".equals(status)) return false;
        activity.ui.post(() -> {
            // 请求完成时用户可能已退出或开始播放其他内容。
            if (!id.equals(requestId)) return;
            if (!current()) { cancel(); return; }
            if (completed) { admit(); return; }
            if ("cancelled".equals(status)) { fail("扫码领取已结束，请重新发起播放"); return; }
            // 旧版小程序会把一次加载失败直接结单。撤下失效入口，用户选择后才新建会话。
            if (dialog != null) dialog.dismiss();
            requestId = null;
            sessionReady = scanned = false;
            dialog = new AppDialog.Builder(activity)
                    .setTitle("expired".equals(status) ? "二维码已过期" : "手机广告暂不可用")
                    .setMessage("可以重新扫码，或选择不方便观看。")
                    .setNeutralButton("退出播放", (d, w) -> cancel())
                    .setNegativeButton("不方便观看", (d, w) -> openCode(true))
                    .setPositiveButton("重新扫码", (d, w) -> openCode(false))
                    .setOnCancelListener(d -> cancel()).show();
        });
        // 先让 UI 按已确认的结果续播，账号队列再刷新资料，避免同步请求阻塞当前分集。
        if (completed) account.rewardGranted();
        return true;
    }

    /** 准备二维码期间返回也提示跳过，等待原会话建立后才允许扣次。 */
    private void returnFromCode() {
        skipAfterCreate = true;
        if (sessionReady) confirmSkip();
    }

    /** 仅扫码弹窗可见时串行查询，手机打开后原地切换为等待观看结果 */
    private void poll(Runnable showScanned) {
        if (!current()) { cancel(); return; }
        if (dialog == null || !dialog.isShowing()) return;
        final AppDialog observed = dialog;
        final String id = requestId;
        CmsAccountSession.enqueue(() -> {
            if (!id.equals(requestId) || skipAfterCreate) return;
            long started = SystemClock.elapsedRealtime();
            long delay = 2000;
            try {
                // 终态不可继续轮询，避免合作方已取消或失败时仍展示无效二维码。
                JSONObject result = account.rewardRequest("GET", "xinghui/sessions/" + id, null);
                if (scanEnded(id, result)) return;
                if (result.optBoolean("scanned")) activity.ui.post(() -> {
                    if (!id.equals(requestId) || scanned) return;
                    scanned = true;
                    if (dialog == observed && observed.isShowing() && current()) showScanned.run();
                });
                // 从本次请求开始计时。慢请求结束后至少留 250 毫秒，不堆积补发。
                delay = Math.max(250, 1000 - (SystemClock.elapsedRealtime() - started));
            } catch (IOException unavailable) {
                // 弱网失败保留两秒间隔，不发奖、不放行。
            }
            activity.ui.postDelayed(() -> { if (dialog == observed && observed.isShowing()) poll(showScanned); }, delay);
        });
    }

    /** 返回提醒只展示原请求的额度，用户确认成功才扣次并恢复播放 */
    private void confirmSkip() {
        final String id = requestId;
        if (id == null) return;
        CmsAccountSession.enqueue(() -> {
            try {
                JSONObject quota = account.rewardRequest("GET", "quota", null);
                int remaining = quota.optInt("monthlyRemaining");
                activity.ui.post(() -> {
                    // 出码或轮询可能已确认到账，不能在下一集播放前弹出上次的跳过提示。
                    if (!id.equals(requestId)) return;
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
                        if (sessionReady) openCode(false);
                        else { requestId = null; chooseChannel(); }
                    });
                    if (remaining > 0) builder.setPositiveButton("确认跳过", (d, w) -> skip());
                    dialog = builder.show();
                });
            } catch (IOException unavailable) {
                activity.ui.post(() -> { if (id.equals(requestId)) fail("无法读取剩余次数，请重试"); });
            }
        });
    }

    /** 跳过与发奖使用原请求号，客户端不指定时长 */
    private void skip() {
        final String id = requestId;
        if (id == null || !current()) { cancel(); return; }
        CmsAccountSession.enqueue(() -> {
            try {
                // 后台排队期间用户可能离页，按点击时的会话扣次并校验回执归属。
                JSONObject result = account.rewardRequest("POST", "sessions/" + id + "/skip", new JSONObject());
                if (!"completed".equals(result.optString("status"))) throw new IOException();
                scanEnded(id, result);
            } catch (IOException unavailable) {
                activity.ui.post(() -> { if (id.equals(requestId)) fail("跳过未成功，请检查剩余次数后重试"); });
            }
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

    /** 退出时移除加载动画、清理渠道状态并停止可见页面的轮询 */
    private void cancel() {
        clearLoading();
        continuation = null;
        directItems = null;
        requestId = null;
        sessionReady = false;
        scanned = false;
        if (dialog != null) dialog.dismiss();
        dialog = null;
    }
}
