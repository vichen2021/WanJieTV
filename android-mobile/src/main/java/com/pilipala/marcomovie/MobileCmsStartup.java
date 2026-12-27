package com.pilipala.marcomovie;

import android.content.ActivityNotFoundException;
import android.content.DialogInterface;
import android.content.Intent;
import android.net.Uri;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.content.Context;
import android.os.SystemClock;
import java.io.IOException;
import java.io.EOFException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import com.pilipala.wjcms.CmsAccountClient;
import com.pilipala.wjcms.CmsAppServices;
import com.pilipala.wjcms.CmsNoticeClient;

/** 手机启动提示由窗口承载，片库成功与否不决定是否执行版本策略 */
final class MobileCmsStartup {
    private CmsAppServices.Init info;
    boolean noticesRead;
    boolean loading;
    private boolean retryable, closed;
    private int attempt;
    private String stage;
    private long started;
    private Runnable retry;
    private ConnectivityManager connectivity;
    private ConnectivityManager.NetworkCallback networkCallback;

    /** 复用共享启动接口；同一时刻只发起一轮请求，短暂连接故障最多尝试三次 */
    void load(MainActivity a, boolean resetAttempts) {
        if (closed || loading || !a.cmsConfigured || a.privateMode || a.switchingPrivacy
                || a.isFinishing() || a.isDestroyed()) return;
        if (resetAttempts) attempt = 0;
        if (retry != null) a.ui.removeCallbacks(retry);
        loading = true;
        retryable = false;
        attempt++;
        stage = "init";
        started = SystemClock.elapsedRealtime();
        // 初次连接超时或断网之后，网络恢复应自动补载，不要求用户发现并点击重试。
        if (networkCallback == null) {
            connectivity = (ConnectivityManager) a.getSystemService(Context.CONNECTIVITY_SERVICE);
            networkCallback = new ConnectivityManager.NetworkCallback() {
                @Override public void onAvailable(Network network) {
                    a.ui.post(() -> networkRestored(a));
                }
                @Override public void onCapabilitiesChanged(Network network, NetworkCapabilities caps) {
                    if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED))
                        a.ui.post(() -> networkRestored(a));
                }
            };
            connectivity.registerNetworkCallback(new NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(), networkCallback);
        }
        refreshEmpty(a);
        CmsAccountScreen.services(a).initializeInBackground(value -> a.ui.post(() -> {
            if (closed || a.privateMode || a.switchingPrivacy) return;
            received(a, value);
            stage = "config";
            // 发布方案缺失不能无限显示加载，也不能退回其它发行端或第三方源。
            if (value.officialConfig.isEmpty())
                failed(a, new IOException("Missing published catalog"), false);
        }), (origin, raw) -> {
            try {
                Cms.Config catalog = Cms.parseConfig(raw, origin);
                if (catalog.sites.isEmpty()) throw new IOException("Empty published catalog");
                a.ui.post(() -> {
                    if (closed || a.privateMode || a.switchingPrivacy) return;
                    loading = false;
                    retryable = false;
                    a.officialConfig = catalog;
                    a.config = catalog;
                    a.configOrigin = origin;
                    if (a.current != null && a.current.home) a.refresh();
                });
            } catch (Exception error) {
                a.ui.post(() -> failed(a, error, false));
            }
        }, error -> a.ui.post(() -> failed(a, error, canRetry(error))));
    }

    /** 仅重试传输故障、限流和服务端临时错误；认证拒绝与配置格式错误保留明确失败 */
    static boolean canRetry(Exception error) {
        if (error instanceof CmsAccountClient.Failure) {
            int status = ((CmsAccountClient.Failure) error).status;
            return status == 429 || status >= 500 && status <= 599;
        }
        return error instanceof SocketTimeoutException || error instanceof SocketException
                || error instanceof UnknownHostException || error instanceof EOFException;
    }

    /** 失败诊断只记录阶段、次数、耗时及异常类型，不记录接口地址和响应内容 */
    private void failed(MainActivity a, Exception error, boolean transientFailure) {
        if (closed || a.privateMode || a.switchingPrivacy) return;
        loading = false;
        retryable = transientFailure;
        int status = error instanceof CmsAccountClient.Failure ? ((CmsAccountClient.Failure) error).status : 0;
        AppLog.w("CmsAccount", "official startup failed stage=" + stage + " attempt=" + attempt
                + " elapsedMs=" + (SystemClock.elapsedRealtime() - started)
                + " type=" + error.getClass().getSimpleName() + " http=" + status, null);
        // 有界重试覆盖已复现的五秒连接超时，持续断网时停止请求，等待系统网络恢复事件。
        if (transientFailure && attempt < 3) {
            loading = true;
            retry = () -> { loading = false; load(a, false); };
            a.ui.postDelayed(retry, attempt * 1500L);
        }
        refreshEmpty(a);
    }

    /** 网络重新可用时补载未成功取得的片库，避免网络回调重复刷新已加载页面 */
    private void networkRestored(MainActivity a) {
        if (!closed && retryable && !loading && a.officialConfig == null) load(a, true);
    }

    /** 状态变化只刷新尚未取得片库的首页，保留设置和用户记录所在页面 */
    private void refreshEmpty(MainActivity a) {
        if (a.officialConfig == null && a.current != null && a.current.home) a.refresh();
    }

    /** Activity 销毁时释放网络监听并取消延迟重试，旧请求不能再更新窗口 */
    void close(MainActivity a) {
        closed = true;
        if (retry != null) a.ui.removeCallbacks(retry);
        if (networkCallback != null) connectivity.unregisterNetworkCallback(networkCallback);
    }

    /** 保存共享层已校验的策略，等待可交互的手机窗口 */
    void received(MainActivity a, CmsAppServices.Init value) {
        info = value;
        showIfReady(a);
    }

    /** 强更优先，其次展示本次启动未读的强制或置顶公告 */
    void showIfReady(MainActivity a) {
        if (info == null
                || a.privateMode
                || a.switchingPrivacy
                || !a.foreground
                || !a.layoutReady
                || a.activeOnboarding != null
                || a.appDialog != null
                || !a.hasWindowFocus()
                || a.isFinishing()
                || a.isDestroyed()) return;
        CmsAppServices.Version required = info.version;
        if (required.required) {
            final String url = required.browserDownload; // 同源 HTTPS 已由产品网关校验。
            AppDialog.Builder card =
                    new AppDialog.Builder(a)
                            .setTitle("需要更新")
                            .setMessage(
                                    (required.name.isEmpty()
                                                    ? "请更新应用后继续使用。"
                                                    : "请升级至 " + required.name + " 后继续使用。")
                                            + (required.notes.isEmpty()
                                                    ? ""
                                                    : "\n" + required.notes)
                                            + (url.isEmpty() ? "\n请通过原下载渠道更新。" : ""))
                            .setNegativeButton("退出应用", (dialog, which) -> a.exitApp());
            if (!url.isEmpty()) card.setPositiveButton("在浏览器更新", null);
            AppDialog dialog = card.create();
            dialog.setCancelable(false);
            dialog.setCanceledOnTouchOutside(false);
            dialog.show();
            if (!url.isEmpty())
                dialog.getButton(DialogInterface.BUTTON_POSITIVE)
                        .setOnClickListener(
                                v -> {
                                    try {
                                        a.startActivity(
                                                new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
                                    } catch (ActivityNotFoundException unavailable) {
                                        a.toast("没有可用的浏览器，请通过原下载渠道更新");
                                    }
                                }); // 返回或无法打开浏览器都不解除强更。
            return;
        }
        if (noticesRead || info.notices.isEmpty()) return;
        // 内容与顺序以共享层筛选后的启动快照为准，不再次请求公告列表。
        StringBuilder body = new StringBuilder();
        boolean forced = false;
        for (CmsNoticeClient.Notice notice : info.notices) {
            if (body.length() != 0) body.append("\n\n");
            body.append(notice.title).append('\n').append(notice.body());
            forced |= notice.isForce;
        }
        AppDialog dialog =
                new AppDialog.Builder(a)
                        .setTitle("应用公告")
                        .setMessage(body.toString())
                        .setPositiveButton("我知道了", (d, w) -> noticesRead = true)
                        .setOnCancelListener(d -> noticesRead = true)
                        .create();
        dialog.setCancelable(!forced);
        dialog.setCanceledOnTouchOutside(!forced);
        dialog.show();
    }
}
