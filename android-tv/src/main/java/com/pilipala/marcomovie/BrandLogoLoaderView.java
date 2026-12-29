// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.graphics.drawable.Animatable;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.DrawableWrapper;
import android.graphics.drawable.LayerDrawable;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;

/** 星汇 TV 的银光掠影，页面、播放器和局部状态共用同一张帧图 */
public final class BrandLogoLoaderView extends View {
    static final int SIZE_DP = 72;
    private static final int COLUMNS = 8;
    private static final int FRAMES = 80;
    private final SilverMark logo;
    private boolean active = true;
    private boolean loopRunning;
    private final MotionLoop.Step frameStep = this::advanceFrame;

    /** 独立等待控件只提供状态说明，不占用遥控器焦点 */
    public BrandLogoLoaderView(Context context) {
        super(context);
        setTag("brand-logo-loader");
        setFocusable(false);
        setContentDescription("正在加载");
        logo = new SilverMark(this);
    }

    /** 从绘制时钟直接取帧，刷新率变化或丢帧都不改变 1.6 秒循环 */
    static int frameIndex(long timeMs, boolean reduced) {
        return reduced ? 0 : (int) (timeMs % MotionTokens.DURATION_LOGO_LOOP_MS)
                * FRAMES / MotionTokens.DURATION_LOGO_LOOP_MS;
    }

    /** 减少动态效果时固定首帧，仅保留品牌标记轻微的明暗呼吸 */
    static float breathingAlpha(float phase) {
        float min = MotionTokens.REDUCE_MOTION_LOGO_MIN_ALPHA;
        float max = MotionTokens.REDUCE_MOTION_LOGO_MAX_ALPHA;
        return min + (max - min) * (float) (0.5 + 0.5 * Math.cos(2.0 * Math.PI * phase));
    }

    /** 在状态文字旁提示等待，不增加焦点节点或改写状态内容 */
    static void setInline(TextView label, boolean loading) {
        Drawable[] icons = label.getCompoundDrawablesRelative();
        if ((icons[0] instanceof SilverMark) == loading) return;
        Drawable start;
        if (loading) {
            SilverMark mark = new SilverMark(label);
            // 菜单项沿用原图标占位，完成后还原图标，文字与焦点留在原处。
            mark.previous = icons[0];
            if (mark.previous != null) {
                mark.setBounds(mark.previous.getBounds());
            } else {
                int side = Math.round(label.getTextSize() * 1.7f);
                mark.setBounds(0, 0, side, Math.min(side, label.getLineHeight()));
            }
            start = mark;
        } else {
            start = ((SilverMark) icons[0]).previous;
        }
        label.setCompoundDrawablesRelative(start, icons[1], icons[2], icons[3]);
    }

    /** 只替换启动横标中的星形图层，保留系统启动窗口的字标和位置 */
    static void bindStartup(ImageView artwork, boolean animate) {
        // 关闭启动动画或请求超时后直接使用静态横标，避免二次解码。
        if (!animate) {
            artwork.setImageResource(R.drawable.tv_start_lockup);
            return;
        }
        MainActivity host = (MainActivity) artwork.getContext();
        LayerDrawable brand = (LayerDrawable) host.getDrawable(R.drawable.tv_start_lockup).mutate();
        // 只有启动页会放大到超过单帧像素，Android 9 起可直接播放高清原稿。
        boolean hd = android.os.Build.VERSION.SDK_INT >= 28 && !host.reduced;
        Drawable star = hd ? host.getDrawable(R.drawable.tv_start_silver) : new SilverMark(artwork);
        // 原稿画布有透明留白，按 144dp 画布与静态横标的 96dp 星形对齐。
        int size = hd ? star.getIntrinsicWidth() : host.dp(144);
        float scale = host.dp(144) / (float) size;
        int left = host.dp(20), top = host.dp(22);
        brand.setDrawableByLayerId(R.id.tv_start_mark, new DrawableWrapper(star) {
            @Override protected void onBoundsChange(Rect bounds) {
                getDrawable().setBounds(0, 0, size, size);
            }

            @Override public void draw(Canvas canvas) {
                // 旧系统的动态 WebP 会忽略负边界，直接移动画布可保持字标不动。
                int save = canvas.save();
                canvas.translate(getBounds().left - left, getBounds().top - top);
                canvas.scale(scale, scale);
                super.draw(canvas);
                canvas.restoreToCount(save);
            }
        });
        artwork.setImageDrawable(brand);
        if (star instanceof Animatable) ((Animatable) star).start();
    }

    /** 兼容不支持动态 WebP 的电视，复用资源缓存中的位图，只切换取样区域 */
    private static final class SilverMark extends BitmapDrawable {
        private final View owner;
        private Drawable previous;
        private final Rect source = new Rect();
        private final Rect destination = new Rect();
        private final int side;
        private Boolean reducedMotionOverride;

        /** 每个宿主只持有自己的画笔和帧坐标 */
        SilverMark(View owner) {
            super(owner.getResources(), ((BitmapDrawable) owner.getContext().getDrawable(R.drawable.tv_ad_silver)).getBitmap());
            this.owner = owner;
            side = getBitmap().getWidth() / COLUMNS;
            setFilterBitmap(true);
        }

        /** 行内图标只占一行字高，绘制时保留正方形的透明边缘 */
        @Override protected void onBoundsChange(Rect bounds) {
            int top = bounds.centerY() - bounds.width() / 2;
            destination.set(bounds.left, top, bounds.right, top + bounds.width());
        }

        /** 嵌入文字和字标时跟随宿主绘制，不注册常驻计时器 */
        @Override public void draw(Canvas canvas) {
            Context context = owner.getContext();
            boolean reduced = resolveEffectiveReducedMotion(reducedMotionOverride,
                    context instanceof MainActivity && ((MainActivity) context).reduced);
            long time = owner.getDrawingTime();
            int frame = frameIndex(time, reduced);
            int x = frame % COLUMNS * side, y = frame / COLUMNS * side;
            source.set(x, y, x + side, y + side);
            float phase = (time % MotionTokens.DURATION_LOGO_LOOP_MS) / (float) MotionTokens.DURATION_LOGO_LOOP_MS;
            getPaint().setAlpha(reduced ? Math.round(255 * breathingAlpha(phase)) : 255);

            canvas.drawBitmap(getBitmap(), source, destination, getPaint());
            // 独立控件由 MotionLoop 管理，复合图标只在宿主实际绘制时申请下一帧。
            if (!(owner instanceof BrandLogoLoaderView)) owner.postInvalidateOnAnimation();
        }
    }

    /** Pure lifecycle predicate controlling whether the 1.6s loader clock may tick. */
    public static boolean shouldRunLoop(
            boolean attached, boolean viewVisible, boolean windowVisible, boolean active) {
        return attached && viewVisible && windowVisible && active;
    }

    public void setActive(boolean active) {
        if (this.active == active) return;
        this.active = active;
        syncLoop();
    }

    /** Resolves effective reduce-motion state (explicit override takes precedence over host). */
    public static boolean resolveEffectiveReducedMotion(
            Boolean explicitOverride, boolean hostReduced) {
        return explicitOverride != null ? explicitOverride.booleanValue() : hostReduced;
    }

    /** 广告等非主页宿主可显式指定减少动态效果 */
    public void setReducedMotion(boolean reduced) {
        Boolean next = Boolean.valueOf(reduced);
        if (next.equals(logo.reducedMotionOverride)) return;
        logo.reducedMotionOverride = next;
        invalidate();
    }

    public boolean isLoopRunning() {
        return loopRunning;
    }

    private boolean canAnimate() {
        return shouldRunLoop(
                UiCompat.isAttached(this),
                getVisibility() == View.VISIBLE && isShown(),
                getWindowVisibility() == View.VISIBLE,
                active);
    }

    private void syncLoop() {
        if (canAnimate()) {
            if (!loopRunning) {
                loopRunning = true;
                MotionLoop.add(frameStep);
            }
        } else if (loopRunning) {
            loopRunning = false;
            MotionLoop.remove(frameStep);
        }
    }

    /** 页面或窗口隐藏后立即退出公共帧循环 */
    private boolean advanceFrame(float dtSeconds) {
        // 动效时钟可能早于页面的可见性回调到达。
        if (!canAnimate()) {
            loopRunning = false;
            return false;
        }
        invalidate();
        return true;
    }

    /** 在通用弹窗中按品牌画布测量，页面指定了固定尺寸时以页面为准 */
    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int side = Math.round(SIZE_DP * getResources().getDisplayMetrics().density);
        setMeasuredDimension(resolveSize(side, widthMeasureSpec), resolveSize(side, heightMeasureSpec));
    }

    /** 在可用区域内居中绘制完整的正方形标记 */
    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        int side = Math.min(w, h);
        int left = (w - side) / 2;
        int top = (h - side) / 2;
        logo.setBounds(left, top, left + side, top + side);
    }

    /** 与行内提示使用同一帧图和绘制时钟 */
    @Override
    protected void onDraw(Canvas canvas) {
        logo.draw(canvas);
    }

    @Override
    public void setVisibility(int visibility) {
        super.setVisibility(visibility);
        syncLoop();
    }

    @Override
    protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        syncLoop();
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        syncLoop();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        syncLoop();
    }

    @Override
    protected void onDetachedFromWindow() {
        if (loopRunning) {
            loopRunning = false;
            MotionLoop.remove(frameStep);
        }
        super.onDetachedFromWindow();
    }
}
