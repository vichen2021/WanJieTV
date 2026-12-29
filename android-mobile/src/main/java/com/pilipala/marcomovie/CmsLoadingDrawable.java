package com.pilipala.marcomovie;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;
import android.view.Gravity;
import android.widget.TextView;

/** 星汇「银光掠影」定稿，按 20 毫秒时间格播放，兼容不支持动画 WebP 的 Android 版本 */
final class CmsLoadingDrawable extends Drawable {
    private static Bitmap sheet;
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Rect frame = new Rect();
    private final Runnable tick = new Runnable() {
        @Override public void run() { invalidateSelf(); }
    };
    private boolean moving;

    /** 同进程的列表、弹窗和播放器共用一张无密度缩放的帧图 */
    CmsLoadingDrawable(MainActivity activity, int sizeDp) {
        if (sheet == null) sheet = BitmapFactory.decodeResource(activity.getResources(), R.drawable.xh_loading);
        int sizePx = activity.dp(sizeDp);
        setBounds(0, 0, sizePx, sizePx);
        moving = !MobileMotion.isReduced(activity);
    }

    /** 保留原状态文案和读屏顺序，居中文案上方放图，其余场景在行首显示 */
    static void bind(TextView label, boolean loading) {
        if (!(label.getContext() instanceof MainActivity)) return;
        MainActivity activity = (MainActivity) label.getContext();
        if (!activity.cmsOriginSupplied) return;
        Drawable[] current = label.getCompoundDrawables();
        boolean bound = current[0] instanceof CmsLoadingDrawable || current[1] instanceof CmsLoadingDrawable;
        if (loading == bound) return;
        if (!loading) {
            label.setCompoundDrawables(null, null, null, null);
            return;
        }
        // 只有随内容收缩的标签才上下排版。定高或铺满父级时顶部图标会与居中文字分离。
        boolean centered = (label.getGravity() & Gravity.HORIZONTAL_GRAVITY_MASK) == Gravity.CENTER_HORIZONTAL
                && (label.getLayoutParams() == null || label.getLayoutParams().height == android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
        CmsLoadingDrawable icon = new CmsLoadingDrawable(activity, centered ? 48 : 28);
        if (!centered) label.setGravity((label.getGravity() & ~Gravity.VERTICAL_GRAVITY_MASK) | Gravity.CENTER_VERTICAL);
        label.setCompoundDrawablePadding(activity.dp(6));
        label.setCompoundDrawables(centered ? null : icon, centered ? icon : null, null, null);
    }

    /** 减少动态效果或暂停时停在定稿首帧 */
    void setMoving(boolean value) {
        if (moving == value) return;
        moving = value;
        if (!moving) unscheduleSelf(tick);
        invalidateSelf();
    }

    /** 用系统时钟定位原稿帧，掉帧不会拖慢 1.6 秒循环，停止绘制后不再续订 */
    @Override public void draw(Canvas canvas) {
        long now = SystemClock.uptimeMillis();
        int index = moving ? (int) (now % MotionTokens.DURATION_LOGO_LOOP_MS / 20) : 0;
        int side = sheet.getWidth() / 8;
        int x = index % 8 * side, y = index / 8 * side;
        // 原稿四周有透明留白，紧凑提示内去掉外侧空像素，保留全部星芒。
        int margin = side / 12;
        frame.set(x + margin, y + margin, x + side - margin, y + side - margin);
        canvas.drawBitmap(sheet, frame, getBounds(), paint);
        if (moving && isVisible()) {
            unscheduleSelf(tick);
            scheduleSelf(tick, now + 20 - now % 20);
        }
    }

    @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
    @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
