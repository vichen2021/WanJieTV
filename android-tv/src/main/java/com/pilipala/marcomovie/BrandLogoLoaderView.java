// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.view.View;

/** Animated TV playback indicator using the same brand mark as the home screen. */
public final class BrandLogoLoaderView extends View {
    static final int SIZE_DP = 72;
    private static final float CYCLE_SECONDS = MotionTokens.DURATION_LOGO_LOOP_MS / 1000f;
    private final Drawable logo;

    private final MainActivity hostActivity;
    private Boolean reducedMotionOverride;
    private boolean active = true;
    private boolean loopRunning;
    private float phase;

    private final MotionLoop.Step frameStep = this::advanceFrame;

    public BrandLogoLoaderView(Context context) {
        super(context);
        setTag("brand-logo-loader");
        setFocusable(false);
        setContentDescription("正在加载");

        this.hostActivity = (context instanceof MainActivity) ? (MainActivity) context : null;

        logo = context.getDrawable(R.drawable.logo_mark).mutate();
    }

    private static float clamp01(float v) {
        return Math.max(0f, Math.min(1f, v));
    }

    private static float easeInOutCubic(float t) {
        float x = clamp01(t);
        if (x < 0.5f) {
            return 4f * x * x * x;
        }
        float inv = -2f * x + 2f;
        return 1f - (inv * inv * inv) * 0.5f;
    }

    /** Normalized traced fraction {@code [0, 1]} along the continuous ribbon M silhouette. */
    public static float computeStrokeFraction(float phase, boolean reducedMotion) {
        if (reducedMotion) return 1f;
        float p = clamp01(phase);
        if (p >= 0.56f) return 1f;
        return easeInOutCubic(p / 0.56f);
    }

    /** Normalized diagonal sheen sweep progress {@code [0, 1]}, or {@code -1} when inactive. */
    public static float computeSheenProgress(float phase, boolean reducedMotion) {
        if (reducedMotion) return -1f;
        float p = clamp01(phase);
        if (p < 0.48f || p > 0.90f) return -1f;
        return easeInOutCubic((p - 0.48f) / (0.90f - 0.48f));
    }

    /**
     * Ribbon opacity at {@code phase}. Under {@code reducedMotion}, breathes gently within {@code
     * [0.72, 1.0]} ({@link MotionTokens#REDUCE_MOTION_LOGO_MIN_ALPHA} .. {@link
     * MotionTokens#REDUCE_MOTION_LOGO_MAX_ALPHA}).
     */
    public static float computeRibbonAlpha(float phase, boolean reducedMotion) {
        float p = clamp01(phase);
        if (reducedMotion) {
            float minA = MotionTokens.REDUCE_MOTION_LOGO_MIN_ALPHA;
            float maxA = MotionTokens.REDUCE_MOTION_LOGO_MAX_ALPHA;
            return minA + (maxA - minA) * (float) (0.5 + 0.5 * Math.cos(2.0 * Math.PI * p));
        }
        if (p <= 0.90f) return 1f;
        if (p <= 0.97f) {
            float t = (p - 0.90f) / 0.07f;
            return 1f - 0.65f * t;
        }
        float t = (p - 0.97f) / 0.03f;
        return 0.35f + 0.65f * t;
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

    private boolean isReducedMotionEffective() {
        return resolveEffectiveReducedMotion(
                reducedMotionOverride, hostActivity != null && hostActivity.reduced);
    }

    public void setReducedMotion(boolean reduced) {
        Boolean next = Boolean.valueOf(reduced);
        if (next.equals(this.reducedMotionOverride)) return;
        this.reducedMotionOverride = next;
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

    private boolean advanceFrame(float dtSeconds) {
        if (!canAnimate()) {
            loopRunning = false;
            return false;
        }
        phase = (phase + Math.min(dtSeconds, 0.05f) / CYCLE_SECONDS) % 1f;
        invalidate();
        return true;
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        int side = Math.min(w, h);
        int left = (w - side) / 2;
        int top = (h - side) / 2;
        logo.setBounds(left, top, left + side, top + side);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        boolean reduced = isReducedMotionEffective();
        float reveal = computeStrokeFraction(phase, reduced);
        logo.setAlpha(Math.round(255 * computeRibbonAlpha(phase, reduced)));
        int save = canvas.save();
        float scale = 0.92f + 0.08f * reveal;
        canvas.scale(scale, scale, getWidth() / 2f, getHeight() / 2f);
        logo.draw(canvas);
        canvas.restoreToCount(save);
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
