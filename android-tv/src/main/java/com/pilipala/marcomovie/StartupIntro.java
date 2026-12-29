package com.pilipala.marcomovie;

import android.view.Gravity;
import android.widget.FrameLayout;
import android.widget.ImageView;

/** The same mark as the system starting window, animated only while startup data is loading. */
final class StartupIntro extends FrameLayout {
    private final MainActivity host;
    final ImageView artwork;

    static void show(MainActivity host) {
        if (host.layoutReady || host.startupIntro != null) return;
        StartupIntro intro = new StartupIntro(host);
        host.startupIntro = intro;
        host.root.addView(intro, new FrameLayout.LayoutParams(-1, -1));
    }

    /** 延续系统启动窗口的图文位置，仅星形图层参与加载动画 */
    private StartupIntro(MainActivity host) {
        super(host);
        this.host = host;
        setTag("startup-intro");
        setBackgroundColor(getResources().getColor(R.color.window_background));
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        setFocusable(false);
        setClickable(false);
        artwork = new ImageView(host);
        artwork.setScaleType(ImageView.ScaleType.FIT_CENTER);
        BrandLogoLoaderView.bindStartup(artwork,
                host.layoutIntro && host.prefs.getBoolean(Prefs.STARTUP_ANIMATION, true));
        int width = getResources().getDimensionPixelSize(R.dimen.tv_start_brand_width);
        int height = getResources().getDimensionPixelSize(R.dimen.tv_start_brand_height);
        addView(artwork, new FrameLayout.LayoutParams(width, height, Gravity.CENTER));
        artwork.setContentDescription("星汇影视");
    }

    /** 暂停时恢复与系统启动窗口相同的静态标志 */
    void stopMotion() {
        artwork.setImageResource(R.drawable.tv_start_lockup);
    }

    /** 首页可用后直接移除启动视图，宿主不再申请下一帧 */
    void cancel() {
        if (getParent() instanceof FrameLayout) ((FrameLayout) getParent()).removeView(this);
        if (host.startupIntro == this) host.startupIntro = null;
    }

    /** 页面被替换时释放启动页引用 */
    @Override
    protected void onDetachedFromWindow() {
        if (host.startupIntro == this) host.startupIntro = null;
        super.onDetachedFromWindow();
    }
}
