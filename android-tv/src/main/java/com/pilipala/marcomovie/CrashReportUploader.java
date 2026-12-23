package com.pilipala.marcomovie;

import com.pilipala.wjcms.CmsAccountSession;
import java.io.File;
import java.io.IOException;
import java.util.List;

/** 使用 TV 现有会员队列，避免与登录续期或手动提交并发。 */
final class CrashReportUploader {
    private CrashReportUploader() {}

    /** 启动时直接后台补交上次异常，不等待首页加载或弹窗确认。 */
    static void onStartup(MainActivity activity) {
        if (activity.privateMode || !activity.cmsConfigured) return;
        CmsAccountSession account = CmsAccountScreen.session(activity);
        if (account == null) return;
        CmsAccountSession.enqueue(() -> {
            CrashReportStore.collectHistoricalExitReasons(activity);
            File files = activity.getFilesDir();
            List<CrashReportStore.CrashReport> pending = CrashReportStore.loadUnsubmittedReports(files);
            if (pending.isEmpty()) return;
            // 首次启动可能在自动登录前就已闪退。复用账号队列原有的恢复流程，主动退出的账号不会重新注册。
            if (!account.hasSession()) {
                try {
                    if (account.restoreOrRegister() == null) return;
                } catch (IOException unavailable) {
                    // 尚未取得会员身份时保留本地记录，不改走匿名接口。
                    return;
                }
            }
            submit(files, pending, account::reportCrash);
        });
    }

    interface Feedback {
        void send(String title, String content) throws IOException;
    }

    /** 每条异常单独建立反馈；网络或登录失败时保留未成功的记录，下次启动再试。 */
    static boolean submit(File files, List<CrashReportStore.CrashReport> reports, Feedback feedback) {
        for (CrashReportStore.CrashReport report : reports) {
            if (report.submitted) continue;
            String category = CrashReportStore.KIND_DIAGNOSTIC.equals(report.kind) ? "运行诊断" : "崩溃";
            String title = "【TV " + category + "】" + report.appVersion + " · " + report.kindLabel()
                    + " · " + report.deviceModel;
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
