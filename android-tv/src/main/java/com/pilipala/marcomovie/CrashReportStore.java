package com.pilipala.marcomovie;

import android.app.ActivityManager;
import android.app.ApplicationExitInfo;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import org.json.JSONObject;

/**
 * 在本机采集、脱敏和限量保存异常退出记录，供星汇反馈及本地预览使用。
 *
 * <p>Never records or surfaces reports while Privacy Space ({@code privateMode}) is active.
 * Strict API 23 compatibility: all Android 11+ ({@code ApplicationExitInfo}) APIs are isolated in
 * {@link Api30ExitReasonHelper}.
 */
final class CrashReportStore {
    static final String DIR_NAME = "crash_reports";
    static final int MAX_REPORTS = 5;
    static final int MAX_REPORT_BYTES = 60 * 1024;
    static final long MAX_AGE_MS = 14L * 24L * 60L * 60L * 1000L;
    static final int MAX_APPLOG_LINES = 80;
    static final int MAX_STACK_CHARS = 12_000;

    static final String KIND_JAVA = "java_exception";
    static final String KIND_NATIVE = "native_crash";
    static final String KIND_LOW_MEMORY = "low_memory";
    static final String KIND_ANR = "anr";
    static final String KIND_DIAGNOSTIC = "manual_diagnostic";

    private static final Pattern URL_PATTERN =
            Pattern.compile("(?i)(https?|rtsp|rtmp|magnet|davs?|ftp)://[^\\s\"'<>()\\]]+");
    private static final Pattern SECRET_KV_PATTERN =
            Pattern.compile(
                    "(?i)\\b(cookie|set-cookie|authorization|token|access_token|refresh_token|"
                            + "password|passwd|pwd|secret|puus|bduss|stoken|api_key|apikey)"
                            + "\\s*[:=]\\s*[^\\s,;\"'&\\r\\n]+");
    private static final Pattern BEARER_PATTERN =
            Pattern.compile("(?i)\\bBearer\\s+[A-Za-z0-9._~+/=-]{8,}");
    private static final Pattern GH_TOKEN_PATTERN =
            Pattern.compile("(?:gh[pousr]_[A-Za-z0-9]{20,}|github_pat_[A-Za-z0-9_]{20,})");
    private static final Pattern LAN_IP_PATTERN =
            Pattern.compile(
                    "\\b(?:10\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}|"
                            + "192\\.168\\.\\d{1,3}\\.\\d{1,3}|"
                            + "172\\.(?:1[6-9]|2\\d|3[01])\\.\\d{1,3}\\.\\d{1,3})\\b");
    private static final Pattern FILE_PATH_PATTERN =
            Pattern.compile(
                    "(?i)(?:file://)?(?:/storage/emulated/[^\\s\"'<>]+|/sdcard/[^\\s\"'<>]+)");

    static final class CrashReport {
        String id = "";
        long timestampMs;
        String kind = KIND_JAVA;
        String screen = "未知页面";
        String summary = "";
        String fingerprint = "";
        String appVersion = "";
        int appVersionCode;
        String edition = "android-tv";
        String deviceModel = "";
        String manufacturer = "";
        String board = "";
        String hardware = "";
        String abi = "";
        String androidRelease = "";
        int sdkInt;
        int memoryClassMb;
        String playbackSnapshot = "";
        String stackTrace = "";
        String recentLogs = "";
        boolean submitted;

        JSONObject toJson() throws Exception {
            JSONObject o = new JSONObject();
            o.put("id", id);
            o.put("timestampMs", timestampMs);
            o.put("kind", kind);
            o.put("screen", screen);
            o.put("summary", summary);
            o.put("fingerprint", fingerprint);
            o.put("appVersion", appVersion);
            o.put("appVersionCode", appVersionCode);
            o.put("edition", edition);
            o.put("deviceModel", deviceModel);
            o.put("manufacturer", manufacturer);
            o.put("board", board);
            o.put("hardware", hardware);
            o.put("abi", abi);
            o.put("androidRelease", androidRelease);
            o.put("sdkInt", sdkInt);
            o.put("memoryClassMb", memoryClassMb);
            o.put("playbackSnapshot", playbackSnapshot);
            o.put("stackTrace", stackTrace);
            o.put("recentLogs", recentLogs);
            o.put("submitted", submitted);
            return o;
        }

        static CrashReport fromJson(JSONObject o) {
            if (o == null) return null;
            CrashReport r = new CrashReport();
            r.id = o.optString("id", "");
            r.timestampMs = o.optLong("timestampMs", 0L);
            r.kind = o.optString("kind", KIND_JAVA);
            r.screen = o.optString("screen", "未知页面");
            r.summary = o.optString("summary", "");
            r.fingerprint = o.optString("fingerprint", "");
            r.appVersion = o.optString("appVersion", "");
            r.appVersionCode = o.optInt("appVersionCode", 0);
            r.edition = o.optString("edition", "android-tv");
            r.deviceModel = o.optString("deviceModel", "");
            r.manufacturer = o.optString("manufacturer", "");
            r.board = o.optString("board", "");
            r.hardware = o.optString("hardware", "");
            r.abi = o.optString("abi", "");
            r.androidRelease = o.optString("androidRelease", "");
            r.sdkInt = o.optInt("sdkInt", 0);
            r.memoryClassMb = o.optInt("memoryClassMb", 0);
            r.playbackSnapshot = o.optString("playbackSnapshot", "");
            r.stackTrace = o.optString("stackTrace", "");
            r.recentLogs = o.optString("recentLogs", "");
            r.submitted = o.optBoolean("submitted", false);
            return r.id.isEmpty() ? null : r;
        }

        String displayTime() {
            SimpleDateFormat fmt = new SimpleDateFormat("MM-dd HH:mm", Locale.US);
            return fmt.format(new Date(timestampMs > 0 ? timestampMs : System.currentTimeMillis()));
        }

        String kindLabel() {
            if (KIND_NATIVE.equals(kind)) return "Native 底层崩溃";
            if (KIND_LOW_MEMORY.equals(kind)) return "内存不足 (OOM/LMK)";
            if (KIND_ANR.equals(kind)) return "无响应 (ANR)";
            if (KIND_DIAGNOSTIC.equals(kind)) return "运行诊断日志";
            return "应用异常闪退";
        }
    }

    private CrashReportStore() {}

    static File reportDir(File filesDir) {
        return new File(filesDir, DIR_NAME);
    }

    /** Strips URLs, tokens, cookies, credentials, LAN IPs, and storage paths before writing. */
    static String sanitize(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String s = raw;
        s = URL_PATTERN.matcher(s).replaceAll("[URL_REDACTED]");
        s = GH_TOKEN_PATTERN.matcher(s).replaceAll("[TOKEN_REDACTED]");
        s = BEARER_PATTERN.matcher(s).replaceAll("Bearer [REDACTED]");
        s = SECRET_KV_PATTERN.matcher(s).replaceAll("$1=[REDACTED]");
        s = LAN_IP_PATTERN.matcher(s).replaceAll("[LAN_IP]");
        s = FILE_PATH_PATTERN.matcher(s).replaceAll("[PATH_REDACTED]");
        return s;
    }

    static String computeFingerprint(String kind, String exceptionType, String stackTrace) {
        String topFrame = "";
        if (stackTrace != null && !stackTrace.isEmpty()) {
            String[] lines = stackTrace.split("\n");
            for (String line : lines) {
                String t = line.trim();
                if (t.startsWith("at com.pilipala.marcomovie.")) {
                    topFrame = t;
                    break;
                }
            }
            if (topFrame.isEmpty()) {
                for (String line : lines) {
                    String t = line.trim();
                    if (t.startsWith("at ")) {
                        topFrame = t;
                        break;
                    }
                }
            }
        }
        String seed =
                (kind == null ? "" : kind)
                        + "|"
                        + (exceptionType == null ? "" : exceptionType)
                        + "|"
                        + topFrame;
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(seed.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(12);
            for (int i = 0; i < 6 && i < digest.length; i++) {
                hex.append(String.format(Locale.US, "%02x", digest[i] & 0xff));
            }
            return hex.toString();
        } catch (Exception e) {
            return String.format(Locale.US, "%08x", seed.hashCode());
        }
    }

    static String formatStackTrace(Throwable error) {
        if (error == null) return "";
        StringWriter sw = new StringWriter(2048);
        PrintWriter pw = new PrintWriter(sw);
        error.printStackTrace(pw);
        pw.flush();
        String sanitized = sanitize(sw.toString());
        if (sanitized.length() > MAX_STACK_CHARS) {
            return sanitized.substring(0, MAX_STACK_CHARS) + "\n... [truncated]";
        }
        return sanitized;
    }

    static String collectSanitizedAppLogs(int maxLines) {
        List<String> all = AppLog.entries();
        if (all.isEmpty()) return "";
        int start = Math.max(0, all.size() - Math.max(1, maxLines));
        StringBuilder sb = new StringBuilder();
        for (int i = start; i < all.size(); i++) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(sanitize(all.get(i)));
        }
        return sb.toString();
    }

    /**
     * Synchronously captures an uncaught Java crash on the crashing thread before handing control
     * to the system default uncaught exception handler.
     */
    static void recordUncaughtCrash(MainActivity activity, Thread thread, Throwable error) {
        if (activity == null || activity.privateMode || error == null) return;
        try {
            File filesDir = activity.getFilesDir();
            if (filesDir == null) return;
            CrashReport report = createBaseReport(activity, KIND_JAVA);
            report.screen = detectScreenLabel(activity);
            report.playbackSnapshot = capturePlaybackSnapshot(activity);
            String exName = error.getClass().getSimpleName();
            if (exName.isEmpty()) exName = error.getClass().getName();
            String msg = sanitize(error.getMessage());
            if (msg.length() > 120) msg = msg.substring(0, 120) + "…";
            report.summary = report.screen + " · " + exName + (msg.isEmpty() ? "" : (": " + msg));
            String threadName = thread == null ? "?" : sanitize(thread.getName());
            report.stackTrace = "Thread: " + threadName + "\n" + formatStackTrace(error);
            report.fingerprint = computeFingerprint(KIND_JAVA, exName, report.stackTrace);
            report.recentLogs = collectSanitizedAppLogs(MAX_APPLOG_LINES);
            saveReport(filesDir, report);
        } catch (Throwable ignored) {
            // Never throw inside an uncaught exception handler.
        }
    }

    /** Creates a manual sanitized diagnostic snapshot (never written inside Privacy Space). */
    static CrashReport buildManualDiagnostic(MainActivity activity) {
        CrashReport report = createBaseReport(activity, KIND_DIAGNOSTIC);
        report.screen = "设置 · 运行诊断";
        report.summary = "手动反馈运行诊断日志";
        report.playbackSnapshot = capturePlaybackSnapshot(activity);
        report.stackTrace = "(用户手动导出当前运行态日志，无未捕获异常堆栈)";
        report.fingerprint =
                computeFingerprint(
                        KIND_DIAGNOSTIC,
                        report.appVersion + "_" + report.sdkInt,
                        report.deviceModel);
        report.recentLogs = collectSanitizedAppLogs(MAX_APPLOG_LINES);
        return report;
    }

    private static CrashReport createBaseReport(MainActivity activity, String kind) {
        CrashReport r = new CrashReport();
        long now = System.currentTimeMillis();
        r.timestampMs = now;
        r.kind = kind;
        r.id = "crash_" + now + "_" + String.format(Locale.US, "%04x", (int) (now & 0xffff));
        try {
            r.appVersion = UpdateManager.installedVersion(activity);
            r.appVersionCode = UpdateManager.installedCode(activity);
            r.edition = activity.isTvDevice() ? "android-tv" : "android-mobile";
        } catch (Throwable ignored) {
        }
        r.deviceModel = safeStr(Build.MODEL);
        r.manufacturer = safeStr(Build.MANUFACTURER);
        r.board = safeStr(Build.BOARD);
        r.hardware = safeStr(Build.HARDWARE);
        r.androidRelease = safeStr(Build.VERSION.RELEASE);
        r.sdkInt = Build.VERSION.SDK_INT;
        if (Build.VERSION.SDK_INT >= 21
                && Build.SUPPORTED_ABIS != null
                && Build.SUPPORTED_ABIS.length > 0) {
            r.abi = safeStr(Build.SUPPORTED_ABIS[0]);
        } else {
            r.abi = safeStr(Build.CPU_ABI);
        }
        try {
            ActivityManager am =
                    (ActivityManager) activity.getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null) r.memoryClassMb = am.getMemoryClass();
        } catch (Throwable ignored) {
        }
        return r;
    }

    private static String detectScreenLabel(MainActivity a) {
        try {
            if (a.current == null) return "启动中";
            if (a.current.player) return a.isLive() ? "直播播放页" : "点播播放页";
            if (a.current.home) return "首页";
            if (a.searchScreen != null) return "搜索页";
            return "详情/浏览页";
        } catch (Throwable ignored) {
            return "未知页面";
        }
    }

    private static String capturePlaybackSnapshot(MainActivity a) {
        try {
            StringBuilder sb = new StringBuilder();
            if (a.prefs != null) {
                int engine = a.prefs.getInt(Prefs.PLAYER_ENGINE, 0);
                int dec = a.prefs.getInt(Prefs.DECODER_MODE, 0);
                int out = a.prefs.getInt(Prefs.VIDEO_OUTPUT, 0);
                sb.append("engine=")
                        .append(engine)
                        .append(", decoder=")
                        .append(dec)
                        .append(", output=")
                        .append(out);
            }
            if (a.player != null) {
                sb.append(", prepared=").append(a.prepared);
                sb.append(", hdr=").append(a.player.isHdrVideo());
                String res = sanitize(a.player.videoResolution());
                if (!res.isEmpty()) sb.append(", res=").append(res);
            }
            return sb.toString();
        } catch (Throwable ignored) {
            return "";
        }
    }

    /**
     * On Android 11+ (API 30+), imports recent Native crashes / LMK OOM kills / ANRs from {@link
     * ActivityManager#getHistoricalProcessExitReasons} so even native/LMK exits (e.g. Android 14
     * TV boxes) can be reviewed and reported on next launch.
     */
    static void collectHistoricalExitReasons(MainActivity activity) {
        if (activity == null || activity.privateMode || Build.VERSION.SDK_INT < 30) return;
        try {
            Api30ExitReasonHelper.collect(activity);
        } catch (Throwable ignored) {
        }
    }

    /** Only Java frame names from the main thread enter a user-reviewable ANR report. */
    static String mainThreadFrames(java.io.InputStream trace) throws java.io.IOException {
        if (trace == null) return "";
        byte[] buffer = new byte[96 * 1024];
        int total = 0, n;
        while (total < buffer.length && (n = trace.read(buffer, total, buffer.length - total)) > 0)
            total += n;
        StringBuilder frames = new StringBuilder();
        boolean main = false;
        int count = 0;
        for (String raw : new String(buffer, 0, total, "UTF-8").split("\\n")) {
            String line = raw.trim();
            if (line.startsWith("\"")) {
                if (main) break;
                main = line.startsWith("\"main\"");
            } else if (main && line.startsWith("at ")) {
                int end = line.indexOf('(');
                if (end > 3 && end <= 240) {
                    String method = line.substring(3, end);
                    if (method.matches("[\\w.$<>]+")) {
                        frames.append("\n  at ").append(method);
                        if (++count == 16) break;
                    }
                }
            }
        }
        return frames.toString();
    }

    private static final class Api30ExitReasonHelper {
        static void collect(MainActivity activity) {
            if (Build.VERSION.SDK_INT < 30) return;
            ActivityManager am =
                    (ActivityManager) activity.getSystemService(Context.ACTIVITY_SERVICE);
            SharedPreferences prefs = activity.prefs;
            File filesDir = activity.getFilesDir();
            if (am == null || prefs == null || filesDir == null) return;
            long lastSeenTs = prefs.getLong(Prefs.CRASH_LAST_EXIT_TS, 0L);
            List<ApplicationExitInfo> reasons =
                    am.getHistoricalProcessExitReasons(activity.getPackageName(), 0, 5);
            if (reasons == null || reasons.isEmpty()) return;

            List<CrashReport> existing = loadReports(filesDir);
            long newestTs = lastSeenTs;
            for (ApplicationExitInfo info : reasons) {
                if (info == null) continue;
                long ts = info.getTimestamp();
                if (ts <= lastSeenTs) continue;
                if (ts > newestTs) newestTs = ts;
                int reason = info.getReason();
                String kind;
                if (reason == ApplicationExitInfo.REASON_CRASH_NATIVE) {
                    kind = KIND_NATIVE;
                } else if (reason == ApplicationExitInfo.REASON_LOW_MEMORY) {
                    kind = KIND_LOW_MEMORY;
                } else if (reason == ApplicationExitInfo.REASON_ANR) {
                    kind = KIND_ANR;
                } else {
                    continue;
                }
                // Dedupe if a Java uncaught crash already captured the same process death (±5s).
                boolean nearExisting = false;
                for (CrashReport ex : existing) {
                    if (Math.abs(ex.timestampMs - ts) <= 5000L) {
                        nearExisting = true;
                        break;
                    }
                }
                if (nearExisting) continue;

                CrashReport r = createBaseReport(activity, kind);
                r.timestampMs = ts;
                r.id = "exit_" + ts + "_" + String.format(Locale.US, "%04x", reason & 0xffff);
                r.screen = "上次运行进程异常终止";
                String desc = sanitize(info.getDescription());
                if (desc.length() > 140) desc = desc.substring(0, 140) + "…";
                r.summary =
                        r.kindLabel()
                                + " (status="
                                + info.getStatus()
                                + (desc.isEmpty() ? ")" : ", " + desc + ")");
                r.stackTrace =
                        "ProcessExitReason: "
                                + reason
                                + "\nStatus/Signal: "
                                + info.getStatus()
                                + "\nPSS(KB): "
                                + info.getPss()
                                + " / RSS(KB): "
                                + info.getRss()
                                + (desc.isEmpty() ? "" : ("\nDescription: " + desc));
                if (reason == ApplicationExitInfo.REASON_ANR) {
                    try (java.io.InputStream input = info.getTraceInputStream()) {
                        String frames = mainThreadFrames(input);
                        if (!frames.isEmpty()) r.stackTrace += "\nMain thread:" + frames;
                    } catch (Exception unavailable) {
                        // Some television firmware supplies an exit reason without a trace.
                    }
                }
                r.fingerprint =
                        computeFingerprint(
                                kind, "reason_" + reason + "_sig_" + info.getStatus(), desc);
                saveReport(filesDir, r);
                existing.add(r);
            }
            if (newestTs > lastSeenTs) {
                prefs.edit().putLong(Prefs.CRASH_LAST_EXIT_TS, newestTs).apply();
            }
        }
    }

    static synchronized void saveReport(File filesDir, CrashReport report) {
        if (filesDir == null || report == null) return;
        File dir = reportDir(filesDir);
        if (!dir.exists() && !dir.mkdirs()) return;
        try {
            byte[] data = encodeBoundedJson(report);
            File target = new File(dir, sanitizeFileName(report.id) + ".json");
            File tmp = new File(dir, target.getName() + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(data);
                out.flush();
            }
            if (!tmp.renameTo(target)) {
                // Fallback direct overwrite on filesystems where rename over existing fails.
                try (FileOutputStream out = new FileOutputStream(target)) {
                    out.write(data);
                    out.flush();
                }
                tmp.delete();
            }
            pruneReports(filesDir, System.currentTimeMillis());
        } catch (Exception ignored) {
        }
    }

    private static byte[] encodeBoundedJson(CrashReport report) throws Exception {
        byte[] raw = report.toJson().toString().getBytes(StandardCharsets.UTF_8);
        if (raw.length <= MAX_REPORT_BYTES) return raw;
        if (report.recentLogs != null && report.recentLogs.length() > 2048) {
            report.recentLogs = report.recentLogs.substring(report.recentLogs.length() - 2048);
            raw = report.toJson().toString().getBytes(StandardCharsets.UTF_8);
        }
        if (raw.length > MAX_REPORT_BYTES
                && report.stackTrace != null
                && report.stackTrace.length() > 4096) {
            report.stackTrace =
                    report.stackTrace.substring(0, 4096) + "\n... [truncated to 60KB budget]";
            raw = report.toJson().toString().getBytes(StandardCharsets.UTF_8);
        }
        return raw;
    }

    static synchronized List<CrashReport> loadReports(File filesDir) {
        List<CrashReport> list = new ArrayList<>();
        if (filesDir == null) return list;
        pruneReports(filesDir, System.currentTimeMillis());
        File dir = reportDir(filesDir);
        File[] files = dir.listFiles();
        if (files == null) return list;
        for (File f : files) {
            if (!f.isFile() || !f.getName().endsWith(".json")) continue;
            try {
                byte[] bytes = readAllBytes(f, MAX_REPORT_BYTES + 4096);
                JSONObject obj = new JSONObject(new String(bytes, StandardCharsets.UTF_8));
                CrashReport r = CrashReport.fromJson(obj);
                if (r != null) list.add(r);
            } catch (Exception ignored) {
                f.delete();
            }
        }
        Collections.sort(list, (a, b) -> Long.compare(b.timestampMs, a.timestampMs));
        return list;
    }

    static List<CrashReport> loadUnsubmittedReports(File filesDir) {
        List<CrashReport> all = loadReports(filesDir);
        List<CrashReport> out = new ArrayList<>();
        for (CrashReport r : all) {
            if (!r.submitted) out.add(r);
        }
        return out;
    }

    /** 单条反馈入库后立即持久化进度，手动诊断不写入崩溃队列。 */
    static synchronized void markSubmitted(File filesDir, CrashReport report) {
        report.submitted = true;
        if (!KIND_DIAGNOSTIC.equals(report.kind)) saveReport(filesDir, report);
    }

    static synchronized void clearAll(File filesDir) {
        if (filesDir == null) return;
        File dir = reportDir(filesDir);
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            f.delete();
        }
    }

    static synchronized void pruneReports(File filesDir, long nowMs) {
        File dir = reportDir(filesDir);
        File[] files = dir.listFiles();
        if (files == null || files.length == 0) return;
        List<File> valid = new ArrayList<>();
        for (File f : files) {
            if (!f.isFile() || !f.getName().endsWith(".json")) {
                f.delete();
                continue;
            }
            if (nowMs - f.lastModified() > MAX_AGE_MS && f.lastModified() > 0) {
                f.delete();
                continue;
            }
            valid.add(f);
        }
        if (valid.size() <= MAX_REPORTS) return;
        Collections.sort(valid, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        for (int i = MAX_REPORTS; i < valid.size(); i++) {
            valid.get(i).delete();
        }
    }

    /** 设置页与 CMS 使用相同的脱敏纯文本，便于直接查看堆栈。 */
    static String formatReport(CrashReport r) {
        String time = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(new Date(r.timestampMs));
        return sanitize("记录时间：" + time + "\n类型：" + r.kindLabel() + " · " + r.fingerprint
                + "\n版本：" + r.appVersion + " (" + r.appVersionCode + ")"
                + "\n设备：" + r.manufacturer + " " + r.deviceModel + " · Android " + r.androidRelease
                + " (API " + r.sdkInt + ") · " + r.abi
                + "\n页面：" + r.screen + "\n摘要：" + r.summary
                + "\n播放状态：" + r.playbackSnapshot + "\n\n异常堆栈：\n" + r.stackTrace
                + "\n\n近期运行日志：\n" + r.recentLogs);
    }

    private static String sanitizeFileName(String raw) {
        if (raw == null || raw.isEmpty()) return "crash_" + System.currentTimeMillis();
        return raw.replaceAll("[^A-Za-z0-9_.-]", "_");
    }

    private static String safeStr(String s) {
        return s == null ? "" : s.trim();
    }

    private static byte[] readAllBytes(File file, int maxBytes) throws IOException {
        try (FileInputStream in = new FileInputStream(file);
                ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int n;
            int total = 0;
            while ((n = in.read(buf)) != -1) {
                total += n;
                if (total > maxBytes) throw new IOException("Crash report exceeds size limit");
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        }
    }
}
