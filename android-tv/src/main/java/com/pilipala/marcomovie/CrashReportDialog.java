package com.pilipala.marcomovie;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import com.pilipala.wjcms.CmsAccountSession;
import java.util.ArrayList;
import java.util.List;

/** 设置中的本机脱敏日志预览和手动补交入口。 */
final class CrashReportDialog {
    private CrashReportDialog() {}

    /** 与启动上传共用账号队列，读取最新提交状态。 */
    static void show(final MainActivity a) {
        if (a == null || a.isFinishing()) return;
        if (a.privateMode) {
            a.toast("隐私空间内不采集也不上报任何崩溃日志");
            return;
        }
        CmsAccountSession.enqueue(
                () -> {
                    CrashReportStore.collectHistoricalExitReasons(a);
                    final List<CrashReportStore.CrashReport> reports =
                            CrashReportStore.loadReports(a.getFilesDir());
                    a.ui.post(
                            () -> {
                                if (a.isFinishing() || a.isDestroyed()) return;
                                renderReviewDialog(a, reports);
                            });
                });
    }

    /** 无异常记录时仍可主动反馈当前运行诊断。 */
    private static void renderReviewDialog(
            final MainActivity a, final List<CrashReportStore.CrashReport> reports) {
        if (reports.isEmpty()) {
            new AppDialog.Builder(a)
                    .setTitle("崩溃日志与问题反馈")
                    .setMessage(
                            "暂无崩溃记录。异常退出后，下次启动将自动上传脱敏日志。你也可以手动上传当前运行诊断。")
                    .setPositiveButton(
                            "上传当前运行诊断",
                            (d, w) -> {
                                List<CrashReportStore.CrashReport> single = new ArrayList<>();
                                single.add(CrashReportStore.buildManualDiagnostic(a));
                                submit(a, single);
                            })
                    .setNegativeButton("关闭", null)
                    .show();
            return;
        }

        final boolean[] selected = new boolean[reports.size()];
        // 已成功入库的记录只供预览，不重复提交。
        boolean hasPending = false;
        for (int i = 0; i < reports.size(); i++) {
            selected[i] = !reports.get(i).submitted;
            if (selected[i]) hasPending = true;
        }

        LinearLayout panel = a.vertical();
        TextView hint =
                a.text(
                        "异常退出后，下次启动将自动上传脱敏日志。你可以预览记录，也可以手动重试上传。",
                        12.5f,
                        0xbce2e8f0);
        hint.setLineSpacing(a.dp(2.5f), 1f);
        panel.addView(hint, new LinearLayout.LayoutParams(-1, -2));
        a.gap(panel, 10);

        ScrollView scroll = new ScrollView(a);
        scroll.setVerticalScrollBarEnabled(true);
        LinearLayout listBox = a.vertical();
        for (int i = 0; i < reports.size(); i++) {
            final int idx = i;
            final CrashReportStore.CrashReport r = reports.get(i);
            LinearLayout row = a.row();
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(a.dp(12), a.dp(9), a.dp(10), a.dp(9));

            final TextView checkView = a.text(selected[idx] ? "☑" : "☐", 16f, 0xff34d399);
            checkView.setTypeface(null, Typeface.BOLD);
            LinearLayout.LayoutParams checkLp = new LinearLayout.LayoutParams(a.dp(26), -2);
            row.addView(checkView, checkLp);

            LinearLayout copy = a.vertical();
            String statusTag = r.submitted ? " [已上传]" : " [待上传]";
            TextView titleTv =
                    a.text(
                            r.displayTime() + " · " + r.summary + statusTag,
                            13f,
                            MainActivity.WHITE);
            titleTv.setTypeface(null, Typeface.BOLD);
            titleTv.setSingleLine(true);
            titleTv.setEllipsize(TextUtils.TruncateAt.END);
            copy.addView(titleTv);

            TextView metaTv =
                    a.text(
                            r.kindLabel()
                                    + " · "
                                    + r.deviceModel
                                    + " · Android "
                                    + r.androidRelease
                                    + " (API "
                                    + r.sdkInt
                                    + ")",
                            11.5f,
                            MainActivity.MUTED);
            metaTv.setSingleLine(true);
            metaTv.setEllipsize(TextUtils.TruncateAt.END);
            metaTv.setPadding(0, a.dp(2), 0, 0);
            copy.addView(metaTv);

            LinearLayout.LayoutParams copyLp = new LinearLayout.LayoutParams(0, -2, 1f);
            copyLp.rightMargin = a.dp(8);
            row.addView(copy, copyLp);

            final LinearLayout toggleBox = a.row();
            toggleBox.setFocusable(!r.submitted);
            toggleBox.setClickable(true);
            UiCompat.setDefaultFocusHighlightEnabled(toggleBox, false);
            toggleBox.setGravity(Gravity.CENTER_VERTICAL);
            toggleBox.addView(row, new LinearLayout.LayoutParams(-1, -2));

            final Runnable restyleRow =
                    () -> {
                        boolean focused = toggleBox.hasFocus();
                        boolean checked = selected[idx];
                        checkView.setText(checked ? "☑" : "☐");
                        checkView.setTextColor(checked ? 0xff34d399 : 0x88cbd5e1);
                        GradientDrawable bg = a.bg(focused ? 0x3834d399 : 0x1a1e293b, 12);
                        bg.setStroke(
                                Math.max(1, a.dp(focused ? 1.5f : 0.8f)),
                                focused ? 0xff6ee7b7 : (checked ? 0x5534d399 : 0x26ffffff));
                        toggleBox.setBackground(bg);
                    };
            restyleRow.run();
            toggleBox.setOnFocusChangeListener((v, f) -> restyleRow.run());
            toggleBox.setOnClickListener(
                    v -> {
                        if (r.submitted) return;
                        selected[idx] = !selected[idx];
                        restyleRow.run();
                    });

            final TextView previewBtn = a.text("预览", 12f, MainActivity.WHITE);
            previewBtn.setFocusable(true);
            previewBtn.setClickable(true);
            UiCompat.setDefaultFocusHighlightEnabled(previewBtn, false);
            previewBtn.setGravity(Gravity.CENTER);
            previewBtn.setPadding(a.dp(10), a.dp(8), a.dp(10), a.dp(8));
            final Runnable restylePreview =
                    () -> {
                        boolean f = previewBtn.hasFocus();
                        GradientDrawable bg = a.bg(f ? 0xffffffff : 0x24ffffff, 10);
                        bg.setStroke(Math.max(1, a.dp(0.8f)), f ? 0xffffffff : 0x33ffffff);
                        previewBtn.setBackground(bg);
                        previewBtn.setTextColor(f ? 0xff10141c : MainActivity.WHITE);
                    };
            restylePreview.run();
            previewBtn.setOnFocusChangeListener((v, f) -> restylePreview.run());
            previewBtn.setOnClickListener(
                    v -> {
                        new AppDialog.Builder(a)
                                .setTitle("脱敏日志预览")
                                .setMessage(CrashReportStore.formatReport(r))
                                .setPositiveButton("返回", null)
                                .show();
                    });

            LinearLayout outerRow = a.row();
            outerRow.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(0, -2, 1f);
            tLp.rightMargin = a.dp(8);
            outerRow.addView(toggleBox, tLp);
            outerRow.addView(previewBtn, new LinearLayout.LayoutParams(-2, -2));

            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(-1, -2);
            if (i + 1 < reports.size()) rowLp.bottomMargin = a.dp(8);
            listBox.addView(outerRow, rowLp);
        }
        scroll.addView(listBox, new LinearLayout.LayoutParams(-1, -2));
        int maxListH =
                Math.min(a.dp(230), Math.max(a.dp(130), Math.round(a.windowHeight() * 0.38f)));
        panel.addView(
                scroll,
                new LinearLayout.LayoutParams(-1, Math.min(maxListH, a.dp(reports.size() * 64))));

        AppDialog.Builder builder =
                new AppDialog.Builder(a)
                        .setTitle("崩溃日志与问题反馈")
                        .setView(panel)
                        .setNeutralButton(
                                "清空记录",
                                (d, w) -> {
                                    CrashReportStore.clearAll(a.getFilesDir());
                                    a.toast("已清空本地崩溃日志");
                                })
                        .setNegativeButton("关闭", null);
        if (hasPending) {
            builder.setPositiveButton(
                    "上传所选日志",
                    (d, w) -> {
                        List<CrashReportStore.CrashReport> chosen = new ArrayList<>();
                        for (int i = 0; i < reports.size(); i++) {
                            if (selected[i]) chosen.add(reports.get(i));
                        }
                        if (chosen.isEmpty()) {
                            a.toast("请勾选待上传的日志");
                            return;
                        }
                        submit(a, chosen);
                    });
        }
        builder.setDefaultFocusButton(hasPending ? android.content.DialogInterface.BUTTON_POSITIVE
                : android.content.DialogInterface.BUTTON_NEGATIVE).show();
    }

    /** 手动上传与自动上传共用会员反馈接口。 */
    private static void submit(MainActivity a, List<CrashReportStore.CrashReport> chosen) {
        CmsAccountSession account = CmsAccountScreen.session(a);
        if (account == null || a.privateMode) {
            a.toast("日志上传失败，请稍后重试。");
            return;
        }
        CmsAccountSession.enqueue(() -> {
            boolean sent = CrashReportUploader.submit(a.getFilesDir(), chosen, account::reportCrash);
            a.ui.post(() -> {
                if (!a.isFinishing() && !a.isDestroyed()) {
                    a.toast(sent ? "日志上传成功。" : "日志上传失败，请稍后重试。");
                }
            });
        });
    }

    static Bitmap renderQrBitmap(String content, int sizePx) {
        if (content == null || content.isEmpty() || sizePx <= 0) return null;
        try {
            BitMatrix matrix =
                    new QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx);
            int[] pixels = new int[sizePx * sizePx];
            for (int y = 0; y < sizePx; y++) {
                for (int x = 0; x < sizePx; x++) {
                    pixels[y * sizePx + x] = matrix.get(x, y) ? Color.BLACK : Color.WHITE;
                }
            }
            return Bitmap.createBitmap(pixels, sizePx, sizePx, Bitmap.Config.ARGB_8888);
        } catch (Exception e) {
            return null;
        }
    }
}
