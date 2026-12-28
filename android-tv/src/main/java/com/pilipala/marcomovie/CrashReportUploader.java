package com.pilipala.marcomovie;

import com.pilipala.wjcms.CmsAccountSession;
import java.io.File;
import java.io.IOException;
import java.util.List;

/** 使用 TV 现有会员队列，避免与登录续期或手动提交并发。 */
final class CrashReportUploader {
    private CrashReportUploader() {}

    /** 启动时后台补交崩溃及播放失败，不等待首页加载或弹窗确认 */
    static void onStartup(MainActivity activity) {
        if (activity.privateMode || !activity.cmsConfigured) return;
        CmsAccountSession account = CmsAccountScreen.session(activity);
        if (account == null) return;
        CmsAccountSession.enqueue(() -> {
            // 队列执行前再次尊重隐私状态，不在隐私空间读取或上传历史记录。
            if (activity.privateMode) return;
            CrashReportStore.collectHistoricalExitReasons(activity);
            submitPending(activity.getFilesDir(), account);
        });
    }

    /** 在恢复策略已耗尽时保存现场并后台上报，失败记录留待下一次启动补交 */
    static void onPlaybackFailure(MainActivity activity, int code, String message, String diagnostics) {
        onPlaybackFailure(activity, code, message, diagnostics, null, null);
    }

    /** 将解析请求上下文交给既有存储和会员队列，不新增上传通道 */
    static void onPlaybackFailure(MainActivity activity, int code, String message, String diagnostics,
            Cms.Site site, Cms.Video video) {
        if (activity.privateMode) return;
        CrashReportStore.CrashReport report =
                CrashReportStore.buildPlaybackFailure(activity, code, message, diagnostics, site, video);
        File files = activity.getFilesDir();
        CmsAccountSession account = activity.cmsConfigured ? CmsAccountScreen.session(activity) : null;
        // 现场在 UI 线程捕获，磁盘和网络沿用会员串行队列，避免阻塞重试或换线操作。
        CmsAccountSession.enqueue(() -> {
            if (activity.privateMode) return;
            CrashReportStore.saveReport(files, report);
            if (account != null) submitPending(files, account);
        });
    }

    /** 复用会员恢复、成功标记和下次补交机制，不新增匿名上传通道 */
    private static void submitPending(File files, CmsAccountSession account) {
        List<CrashReportStore.CrashReport> pending = CrashReportStore.loadUnsubmittedReports(files);
        if (pending.isEmpty()) return;
        // 首次异常可能早于自动登录；主动退出的账号仍由原恢复流程决定是否上传。
        if (!account.hasSession()) {
            try {
                if (account.restoreOrRegister() == null) return;
            } catch (IOException unavailable) {
                return;
            }
        }
        submit(files, pending, account::reportCrash);
    }

    interface Feedback {
        void send(String title, String content) throws IOException;
    }

    /** 每条异常按实际类型建立反馈，网络或登录失败时保留未成功记录 */
    static boolean submit(File files, List<CrashReportStore.CrashReport> reports, Feedback feedback) {
        for (CrashReportStore.CrashReport report : reports) {
            if (report.submitted) continue;
            String category = CrashReportStore.KIND_DIAGNOSTIC.equals(report.kind) ? "运行诊断" : "崩溃";
            if (CrashReportStore.KIND_PLAYBACK.equals(report.kind)) category = "播放失败";
            String title = "【TV " + category + "】" + report.appVersion + " · " + report.kindLabel()
                    + " · " + report.deviceModel;
            if (CrashReportStore.KIND_PLAYBACK.equals(report.kind) && report.stackTrace.startsWith("phase=live-")) {
                title = "【TV 直播失败】" + report.appVersion + " · " + report.deviceModel + " · " + report.summary;
            } else if (CrashReportStore.KIND_PLAYBACK.equals(report.kind)
                    && report.stackTrace.startsWith("phase=auto-line;")) {
                // 后台可按标题区分自动换线与最终无法起播。
                title = "【TV 自动换线】" + report.appVersion + " · " + report.summary;
            }
            try {
                // CMS 标题上限 100 字符，详情保留完整设备信息及脱敏异常堆栈。
                feedback.send(title.substring(0, Math.min(title.length(), 100)), CrashReportStore.formatReport(report));
                CrashReportStore.markSubmitted(files, report);
            } catch (IOException unavailable) {
                return false;
            }
        }
        return true;
    }
}
