package com.pilipala.marcomovie;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Intent;
import android.os.Bundle;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** 断网模拟器上的真实页面验收；只在独立测试 APK 中注入加载和失败状态 */
public final class MobileProductUiProbe extends Instrumentation {
    private MainActivity a;
    private String scenario;
    private int theme;
    private com.pilipala.wjcms.CmsAccountSession fixtureAccount;
    private android.content.SharedPreferences fixtureState;
    private final CountDownLatch created = new CountDownLatch(1);
    private final CountDownLatch contentReady = new CountDownLatch(1);
    private final CountDownLatch enrichmentReady = new CountDownLatch(1);

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        scenario = args.getString("scenario", "loading-light");
        start();
    }

    @Override public void callActivityOnCreate(Activity activity, Bundle state) {
        if (activity instanceof MainActivity && scenario.startsWith("account-auto-")) prepareAccountFixture();
        super.callActivityOnCreate(activity, state);
        if (activity instanceof MainActivity) {
            a = (MainActivity) activity;
            a.ui.post(() -> created.countDown());
        }
    }

    /** 每个场景启动真实 Activity，保留窗口和导航；测试结束恢复主题 */
    @Override public void onStart() {
        try {
            getTargetContext().startActivity(new Intent(getTargetContext(), MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            if (!created.await(20, TimeUnit.SECONDS)) throw new AssertionError("Activity unavailable");
            if (scenario.startsWith("playback-") || scenario.startsWith("silver-buffer")) {
                try (java.io.InputStream input = getContext().getAssets().open("fixture.mp4");
                        java.io.OutputStream output = new java.io.FileOutputStream(new java.io.File(a.getFilesDir(), "r11-silent.mp4"))) {
                    byte[] buffer = new byte[8192];
                    for (int n; (n = input.read(buffer)) != -1;) output.write(buffer, 0, n);
                }
            }
            Thread.sleep(1500);
            if (scenario.equals("account-auto-logout")) {
                CountDownLatch exited = new CountDownLatch(1);
                com.pilipala.wjcms.CmsAccountSession.enqueue(() -> { fixtureAccount.logout(); exited.countDown(); });
                if (!exited.await(10, TimeUnit.SECONDS)) throw new AssertionError("logout timeout");
            }
            final boolean waitingDetail = scenario.equals("silver-detail") || scenario.equals("branding-loader")
                    || scenario.equals("silver-reduced");
            final boolean waitingSearch = scenario.startsWith("silver-search");
            final boolean waitingCategory = scenario.equals("silver-category");
            runOnMainSync(() -> {
                theme = a.mobilePrefs().getInt(Prefs.THEME_MODE, 0);
                a.mobilePrefs().edit().putInt(Prefs.THEME_MODE,
                        scenario.endsWith("dark") ? 2 : 1).commit();
                if (a.startupIntro != null) a.startupIntro.cancel();
                a.cmsStartup.close(a);
                // 测试提前关闭监听后，正常销毁阶段无需再次注销同一个回调。
                try {
                    java.lang.reflect.Field callback = MobileCmsStartup.class.getDeclaredField("networkCallback");
                    callback.setAccessible(true);
                    callback.set(a.cmsStartup, null);
                } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
                a.cmsStartup.loading = scenario.startsWith("loading-");
                a.config = a.officialConfig = null;
                // 测试首屏影片请求阶段；数据只来自内存夹具，不使用服务端或外部海报。
                if (scenario.equals("content-transition") || waitingSearch || waitingDetail || waitingCategory) {
                    Cms.Site site = new Cms.Site();
                    site.key = "r8-fixture";
                    site.name = "测试内容";
                    site.type = 1;
                    site.api = "https://fixture.test";
                    a.config = a.officialConfig = new Cms.Config();
                    a.config.sites.add(site);
                    a.homeData.clear();
                    a.engines.put(site.key, new SourceEngine() {
                        public String home() throws Exception {
                            if (!waitingCategory && !contentReady.await(35, TimeUnit.SECONDS))
                                throw new AssertionError("fixture timeout");
                            return "{\"class\":[{\"type_id\":\"1\",\"type_name\":\"电影\"}],\"list\":[{\"vod_id\":\"offline\",\"vod_name\":\"离线验收影片\"}]}";
                        }
                        public String category(String id, int page) throws Exception {
                            if (waitingCategory) contentReady.await(25, TimeUnit.SECONDS);
                            return home();
                        }
                        public String detail(String id) throws Exception {
                            contentReady.await(20, TimeUnit.SECONDS);
                            return "{}";
                        }
                        public String search(String query, int page) throws Exception {
                            contentReady.await(20, TimeUnit.SECONDS);
                            return "{\"list\":[{\"vod_id\":\"star\",\"vod_name\":\"星河\"}]}";
                        }
                        public boolean requiresExternalRuntime() { return false; }
                    });
                }
                if (scenario.equals("home-progressive")) prepareProgressiveHome();
                MobileRootShell.activeTab = MobileRootShell.TAB_HOME;
                a.home();
                if (scenario.startsWith("playback-") || scenario.startsWith("silver-buffer")) preparePlaybackDetail();
                if (waitingSearch) MobileRootShell.openSearch(a, "星河");
                if (waitingDetail) {
                    a.reduced = scenario.equals("silver-reduced");
                    Cms.Video movie = new Cms.Video();
                    movie.title = "风与海";
                    movie.id = "silver-fixture";
                    a.open(new MainActivity.Screen(() -> a.detail(a.config.sites.get(0), movie)), true);
                }
                if (scenario.startsWith("account-auto-")) {
                    if (scenario.equals("account-auto-my")) MobileRootShell.openTab(a, MobileRootShell.TAB_LIBRARY);
                    else CmsAccountScreen.open(a);
                }
                if (scenario.equals("settings")) MobileRootShell.openTab(a, MobileRootShell.TAB_SETTINGS);
                if (scenario.equals("content-settings")) {
                    MobileRootShell.openTab(a, MobileRootShell.TAB_SETTINGS);
                    MobileRootShell.settingsSubPage = MobileSettingsIndex.SUB_SOURCES;
                    a.mobileShell.switchTab(MobileRootShell.TAB_SETTINGS);
                }
                if (scenario.equals("live")) MobileRootShell.openTab(a, MobileRootShell.TAB_LIVE);
                if (scenario.equals("library")) MobileRootShell.openTab(a, MobileRootShell.TAB_LIBRARY);
                if (scenario.equals("search")) MobileRootShell.openSearch(a, "test");
                if (scenario.equals("account-error")) {
                    a.cmsConfigured = false;
                    CmsAccountScreen.open(a);
                }
                if (scenario.equals("detail-unavailable")) {
                    Cms.Video video = new Cms.Video();
                    video.id = "offline-ui";
                    video.title = "测试影片";
                    a.detail(MobileCuratedDiscovery.curatedSiteSentinel(), video);
                }
                if (scenario.equals("branding-about")) {
                    MobileRootShell.openTab(a, MobileRootShell.TAB_SETTINGS);
                    MobileRootShell.settingsSubPage = MobileSettingsIndex.SUB_STORAGE;
                    a.mobileShell.switchTab(MobileRootShell.TAB_SETTINGS);
                }
                if (scenario.equals("branding-startup")) {
                    // 固定真实启动组件的完整一帧，便于检查资源；不把此场景计为冷启动联网验收。
                    StartupIntro intro = new StartupIntro(a);
                    ((android.widget.FrameLayout) a.findViewById(android.R.id.content)).addView(intro,
                            new android.widget.FrameLayout.LayoutParams(-1, -1));
                    intro.release();
                    intro.artwork.progress = 1f;
                    intro.artwork.invalidate();
                }
            });
            Thread.sleep(2500);
            if (waitingCategory) {
                runOnMainSync(() -> a.root.findViewWithTag("home-tab:1").performClick());
                Thread.sleep(900);
            }
            if (scenario.startsWith("playback-") && !scenario.equals("playback-preview")) {
                // 打开详情后不得再触发播放按钮，直接核验生产自动播放链路
                awaitDecodedVideo(false, 100);
                runOnMainSync(() -> {
                    if (a.inlinePlayer == null || a.inlinePlayer.isClosed()) throw new AssertionError("inline player unavailable");
                    if (a.root.findViewWithTag("detail-play").isShown()) throw new AssertionError("preview play button still shown");
                    assertLocalVideoPlaying();
                    View scroll = a.root.findViewWithTag("detail-scroll");
                    if (scroll == null || !scroll.isShown()) throw new AssertionError("details replaced by drawer");
                    View slot = a.root.findViewWithTag("detail-inline-slot");
                    int[] playerXY = new int[2], detailsXY = new int[2];
                    slot.getLocationOnScreen(playerXY); scroll.getLocationOnScreen(detailsXY);
                    if (detailsXY[1] < playerXY[1] + slot.getHeight()) throw new AssertionError("details overlap player");
                    if (scenario.equals("playback-synopsis")) a.root.findViewWithTag("detail-synopsis-sheet-btn").performClick();
                    if (scenario.equals("playback-more")) a.root.findViewWithTag("detail-more").performClick();
                    if (scenario.equals("playback-switch")) {
                        a.root.findViewWithTag("detail-line-pill:line-2").performClick();
                        View episode = a.root.findViewWithTag("episode:线路二:1");
                        if (episode == null) episode = a.root.findViewWithTag("ep-card:线路二:1");
                        if (episode == null) throw new AssertionError("episode target missing");
                        episode.performClick();
                    }
                    if (scenario.equals("playback-scroll")) {
                        int top = slot.getTop();
                        scroll.scrollTo(0, a.dp(500));
                        if (slot.getTop() != top) throw new AssertionError("player moved with details");
                    }
                });
                Thread.sleep(1200);
                if (scenario.equals("playback-gestures")) verifyPortraitGestures();
                if (scenario.startsWith("playback-parser-")) verifyLineSwitch();
                if (scenario.startsWith("playback-fullscreen-return")) {
                    final MoviePlayer[] original = new MoviePlayer[1];
                    final int[] fullPosition = {0};
                    runOnMainSync(() -> { original[0] = localPlayer(); original[0].seekTo(30000); });
                    Thread.sleep(700);
                    runOnMainSync(() -> {
                        Log.i("ProductUiProbe", "CHECK before fullscreen positionMs=" + original[0].getCurrentPosition()
                                + " sameInline=" + (original[0] == localPlayer()) + " duration=" + original[0].getDuration()
                                + " playing=" + original[0].isPlaying()
                                + " intro=" + a.prefs.getInt(Prefs.SKIP_INTRO, 0) + " outro=" + a.prefs.getInt(Prefs.SKIP_OUTRO, 0));
                        findDescription(a.root, "横屏全屏").performClick();
                        Log.i("ProductUiProbe", "CHECK immediate fullscreen sameEngine=" + (a.player == original[0])
                                + " positionMs=" + (a.player == null ? -1 : a.player.getCurrentPosition()));
                    });
                    Thread.sleep(6000);
                    awaitDecodedVideo(true, 31000);
                    runOnMainSync(() -> {
                        if (a.current == null || !a.current.player) throw new AssertionError("fullscreen unavailable");
                        Log.i("ProductUiProbe", "CHECK fullscreen entered sameEngine=" + (a.player == original[0])
                                + " positionMs=" + (a.player == null ? -1 : a.player.getCurrentPosition())
                                + " episode=" + (a.activeEpisode == null ? "none" : a.activeEpisode.name));
                        if (a.player == null || a.player.getCurrentPosition() < 31000 || !a.player.isPlaying())
                            throw new AssertionError("fullscreen lost position");
                        fullPosition[0] = a.player.getCurrentPosition();
                        a.onBackPressed();
                    });
                    // Media3 复用原引擎，解码就绪时竖屏详情可能仍在重新布局。
                    Thread.sleep(2500);
                    awaitDecodedVideo(false, 100);
                    runOnMainSync(() -> {
                        View scroll = a.root.findViewWithTag("detail-scroll");
                        if (scroll == null || !scroll.isShown()) throw new AssertionError("details not restored");
                        assertLocalVideoPlaying();
                        if (localPlayer().getCurrentPosition() < fullPosition[0] - 1000)
                            throw new AssertionError("return lost position");
                        if (!localPlayer().isPlaying()) throw new AssertionError("return unexpectedly paused");
                        // 横竖屏返回后正文不能保留海报前景色或旧季标题。
                        if (findText(scroll, "选集") == null) throw new AssertionError("episode heading not restored");
                        TextView year = findText(scroll, "2026");
                        if (year == null || year.getCurrentTextColor() != MobileTheme.of(a).textSecondary)
                            throw new AssertionError("metadata theme not restored");
                        Log.i("ProductUiProbe", "CHECK fullscreen returned to playing detail");
                    });
                }
            }
            // 用真实播放器的缓冲回调模拟中途等待，首播和解码仍走本地无声样片。
            if (scenario.startsWith("silver-buffer")) {
                awaitDecodedVideo(false, 100);
                runOnMainSync(this::assertLocalVideoPlaying);
                if (scenario.endsWith("full")) {
                    runOnMainSync(() -> findDescription(a.root, "横屏全屏").performClick());
                    awaitDecodedVideo(true, 100);
                }
                runOnMainSync(() -> (scenario.endsWith("full") ? a.player : localPlayer()).notifyBuffering(true));
                Thread.sleep(700);
            }
            if (scenario.equals("account-auto-password")) {
                runOnMainSync(() -> findText(a.getWindow().getDecorView(), "设置密码").performClick());
            }
            runOnMainSync(() -> {
                View root = a.getWindow().getDecorView();
                String visible = visibleText(root);
                if (!"星汇影视".contentEquals(a.getApplicationInfo().loadLabel(a.getPackageManager())))
                    throw new AssertionError("Wrong installed app name");
                for (String oldBrand : new String[]{"玩界账号", "Marco Movie", "MARCO 影院"})
                    if (visible.contains(oldBrand)) throw new AssertionError("Old visible brand: " + oldBrand);
                for (String forbidden : new String[]{"内置", "连接片库", "连接片源", "未配置手机产品服务",
                        "添加订阅资源", "全源手动搜索", "切换其他片源", "正在解析", "解析失败"}) {
                    if (visible.contains(forbidden)) throw new AssertionError("visible copy: " + forbidden);
                }
                if (scenario.startsWith("account-auto-")) {
                    if (fixtureState.getInt("registered", 0) != 1) throw new AssertionError("registered again");
                    boolean loggedOut = scenario.equals("account-auto-logout") || scenario.equals("account-auto-after-logout");
                    if (loggedOut) {
                        if (fixtureAccount.hasSession() || !visible.contains("登录")) throw new AssertionError("logout not retained");
                    } else {
                        if (fixtureAccount.verifiedMemberId().isEmpty() || (!scenario.equals("account-auto-password") && !visible.contains("离线验收账号")))
                            throw new AssertionError("automatic account unavailable");
                        if (scenario.equals("account-auto-restore") && fixtureState.getInt("refreshed", 0) < 1)
                            throw new AssertionError("saved session not restored");
                    }
                }
                int count = visibleLoaders(root);
                if (scenario.startsWith("silver-") || scenario.equals("branding-loader")) {
                    if (count != 1) throw new AssertionError("Expected one loading star, found " + count);
                    View destination;
                    if (waitingSearch) {
                        destination = root.findViewWithTag("search-results");
                    } else if (waitingDetail) {
                        destination = root.findViewWithTag(root.findViewWithTag("detail-actions") != null
                                ? "detail-hero" : "detail-resources");
                    } else if (waitingCategory) {
                        destination = root.findViewWithTag("home-catalog-grid");
                    } else {
                        destination = scenario.endsWith("full") ? a.playbackLayer : root.findViewWithTag("detail-inline-slot");
                    }
                    if (destination == null || visibleLoaders(destination) != 1)
                        throw new AssertionError("Loader outside destination in " + scenario);
                    if (waitingSearch || waitingDetail) {
                        View cue = destination.findViewWithTag(waitingSearch ? "search-results-loading" : "detail-loading");
                        android.graphics.Rect bounds = new android.graphics.Rect();
                        android.graphics.Rect content = new android.graphics.Rect();
                        if (cue == null || !cue.getGlobalVisibleRect(bounds) || !destination.getGlobalVisibleRect(content)
                                || !content.contains(bounds) || bounds.height() != cue.getHeight())
                            throw new AssertionError("Loading cue clipped or outside requested content");
                        TextView caption = (TextView) cue;
                        if (!(caption.getCompoundDrawables()[1] instanceof CmsLoadingDrawable)
                                || caption.getTotalPaddingTop() - caption.getCompoundPaddingTop() > 1)
                            throw new AssertionError("Loading star separated from its caption");
                    }
                    android.graphics.BitmapFactory.Options dimensions = new android.graphics.BitmapFactory.Options();
                    dimensions.inJustDecodeBounds = true;
                    android.graphics.BitmapFactory.decodeResource(a.getResources(), R.drawable.xh_loading, dimensions);
                    if (dimensions.outWidth * 10 != dimensions.outHeight * 8) throw new AssertionError("Wrong animation atlas");
                } else if (scenario.startsWith("loading-") || scenario.equals("content-transition")
                        || scenario.equals("detail-unavailable") || scenario.equals("playback-playing")) {
                    if (count != 0) throw new AssertionError("Unexpected loading star");
                }
                View skeleton = root.findViewWithTag("home-loading-skeleton");
                if (scenario.equals("home-progressive")) {
                    if (enrichmentReady.getCount() != 1 || !visible.contains("首批影片"))
                        throw new AssertionError("first results withheld until enrichment");
                    if (skeleton != null && skeleton.isShown()) throw new AssertionError("first results covered");
                }
                if (scenario.startsWith("loading-") || scenario.equals("content-transition")) {
                    if (skeleton == null || !skeleton.isShown() || skeleton.getHeight() < a.dp(300))
                        throw new AssertionError("Homepage skeleton missing");
                    if (visible.contains("重试") || visible.contains("查看我的记录") || visible.contains("正在加载"))
                        throw new AssertionError("Loading state contains visible actions or status text");
                }
                Log.i("ProductUiProbe", "READY " + scenario);
            });
            if (scenario.equals("home-progressive")) {
                Thread.sleep(6000);
                enrichmentReady.countDown();
                Thread.sleep(2500);
                runOnMainSync(() -> {
                    String text = visibleText(a.getWindow().getDecorView());
                    if (!text.contains("补充影片 24")) throw new AssertionError("remaining rows missing");
                    if (text.contains("首批影片")) throw new AssertionError("old result duplicated");
                    Log.i("ProductUiProbe", "READY home-enriched");
                });
            }
            if (scenario.equals("content-transition")) {
                Thread.sleep(6000);
                contentReady.countDown();
                Thread.sleep(2500);
                runOnMainSync(() -> {
                    View root = a.getWindow().getDecorView();
                    View skeleton = root.findViewWithTag("home-loading-skeleton");
                    if (skeleton != null && skeleton.isShown()) throw new AssertionError("Skeleton covered loaded content");
                    if (!visibleText(root).contains("离线验收影片")) throw new AssertionError("Loaded content missing");
                    Log.i("ProductUiProbe", "READY content-loaded");
                });
            }
            if (scenario.equals("account-auto-password")) {
                Thread.sleep(6000);
                runOnMainSync(() -> {
                    View root = a.getWindow().getDecorView();
                    if (findInput(root, "原密码") != null) throw new AssertionError("random password requested");
                    findInput(root, "新密码").setText("fixture-new-password");
                    findInput(root, "确认新密码").setText("fixture-new-password");
                    findText(root, "保存密码").performClick();
                });
                Thread.sleep(2500);
                runOnMainSync(() -> {
                    if (fixtureAccount.hasSession() || !visibleText(a.getWindow().getDecorView()).contains("密码已更新"))
                        throw new AssertionError("set password did not complete");
                    Log.i("ProductUiProbe", "READY account-password-saved");
                });
            }
            if (scenario.startsWith("silver-buffer") || waitingDetail || waitingSearch || waitingCategory) {
                Thread.sleep(4600);
                runOnMainSync(() -> {
                    if (scenario.startsWith("silver-buffer")) {
                        (scenario.endsWith("full") ? a.player : localPlayer()).notifyBuffering(false);
                    } else if (waitingSearch) {
                        View pause = a.root.findViewWithTag("search-pause-resume-btn");
                        pause.performClick();
                        if (visibleLoaders(a.root) != 0) throw new AssertionError("Paused search kept spinning");
                        pause.performClick();
                        if (visibleLoaders(a.root.findViewWithTag("search-results")) != 1)
                            throw new AssertionError("Resuming search did not restore the results loader");
                        if (scenario.equals("silver-search")) a.root.findViewWithTag("search-stop-btn").performClick();
                    }
                    contentReady.countDown();
                });
                Thread.sleep(1300);
                runOnMainSync(() -> {
                    if (visibleLoaders(a.getWindow().getDecorView()) != 0) throw new AssertionError("Loader stayed on screen");
                });
            }
            // 留出原始 adb 截屏窗口；不在测试中合成或绘制验收截图。
            Thread.sleep(scenario.startsWith("silver-") ? 5000 : 12000);
            runOnMainSync(() -> a.mobilePrefs().edit().putInt(Prefs.THEME_MODE, theme).commit());
            finish(Activity.RESULT_OK, new Bundle());
        } catch (Throwable error) {
            Log.e("ProductUiProbe", "FAILED " + scenario, error);
            Bundle result = new Bundle();
            result.putString("failure", error.toString());
            finish(Activity.RESULT_CANCELED, result);
        }
    }

    /** 统计实际可见的加载图标，覆盖独立控件及复用状态行的场景 */
    private int visibleLoaders(View view) {
        if (!view.isShown()) return 0;
        if (view instanceof BrandLogoLoaderView) return 1;
        int count = 0;
        if (view instanceof TextView) {
            for (android.graphics.drawable.Drawable icon : ((TextView) view).getCompoundDrawables()) {
                if (icon instanceof CmsLoadingDrawable) count++;
            }
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) count += visibleLoaders(group.getChildAt(i));
        }
        return count;
    }

    /** 轮询真实首帧和播放进度，避免低速模拟器在冷启动解码期间被固定延时误判 */
    private void awaitDecodedVideo(boolean fullscreen, int minPositionMs) throws InterruptedException {
        long end = android.os.SystemClock.elapsedRealtime() + 18000;
        boolean[] decoded = {false};
        do {
            runOnMainSync(() -> {
                MoviePlayer engine = fullscreen ? a.player : a.inlinePlayer == null ? null : localPlayer();
                decoded[0] = engine != null && engine.isPlaying() && engine.getVideoWidth() == 640
                        && engine.getVideoHeight() == 360 && engine.getCurrentPosition() >= minPositionMs;
            });
            if (decoded[0]) return;
            Thread.sleep(200);
        } while (android.os.SystemClock.elapsedRealtime() < end);
        throw new AssertionError("silent fixture did not start playing");
    }

    /** 检查真实解码器的画面尺寸和播放进度，不把黑色播放器容器当成播放成功 */
    private void assertLocalVideoPlaying() {
        MoviePlayer player = localPlayer();
        if (player == null || player.getVideoWidth() <= 0 || player.getVideoHeight() <= 0
                || player.getCurrentPosition() < 100) throw new AssertionError("local video not decoded");
        Log.i("ProductUiProbe", "CHECK decoded " + player.getVideoWidth() + "x" + player.getVideoHeight()
                + " positionMs=" + player.getCurrentPosition());
    }

    /** 读取正式内联播放器持有的引擎，验证全屏切换的进度连续性 */
    private MoviePlayer localPlayer() {
        try {
            java.lang.reflect.Field field = MobileInlinePlayer.class.getDeclaredField("player");
            field.setAccessible(true);
            return (MoviePlayer) field.get(a.inlinePlayer);
        } catch (ReflectiveOperationException error) { throw new AssertionError(error); }
    }

    /** 注入真实触摸事件，由 Android 手势识别器判别单击和双击 */
    private void tapVideo(int count) throws Exception {
        View slot = a.root.findViewWithTag("detail-inline-slot");
        int[] xy = new int[2];
        runOnMainSync(() -> slot.getLocationOnScreen(xy));
        float x = xy[0] + slot.getWidth() * 0.7f;
        float y = xy[1] + slot.getHeight() * 0.55f;
        for (int i = 0; i < count; i++) {
            long now = android.os.SystemClock.uptimeMillis();
            android.view.MotionEvent down = android.view.MotionEvent.obtain(now, now, 0, x, y, 0);
            android.view.MotionEvent up = android.view.MotionEvent.obtain(now, now + 40, 1, x, y, 0);
            sendPointerSync(down); sendPointerSync(up); down.recycle(); up.recycle();
            Thread.sleep(70);
        }
        Thread.sleep(600);
    }

    /** 验证空白画面单击不暂停，双击暂停/继续，显式暂停按钮仍单击生效 */
    private void verifyPortraitGestures() throws Exception {
        tapVideo(1);
        runOnMainSync(() -> {
            if (!localPlayer().isPlaying()) throw new AssertionError("single tap paused playback");
            if (findDescription(a.root, "播放或暂停").isShown()) throw new AssertionError("single tap did not hide controls");
        });
        tapVideo(1);
        runOnMainSync(() -> {
            if (!localPlayer().isPlaying() || !findDescription(a.root, "播放或暂停").isShown())
                throw new AssertionError("single tap did not restore controls while playing");
        });
        tapVideo(2);
        runOnMainSync(() -> { if (localPlayer().isPlaying()) throw new AssertionError("double tap did not pause"); });
        tapVideo(2);
        runOnMainSync(() -> {
            if (!localPlayer().isPlaying()) throw new AssertionError("double tap did not resume");
            findDescription(a.root, "播放或暂停").performClick();
            if (localPlayer().isPlaying()) throw new AssertionError("pause button ignored");
            findDescription(a.root, "播放或暂停").performClick();
            Log.i("ProductUiProbe", "CHECK single controls-only, double pause/resume, button pause PASS");
        });
    }

    /** 从真实全屏线路菜单选择目标行，避免只调用底层切线方法 */
    private void chooseFullscreenLine(String label) {
        a.playbackControls.chooseLine();
        try {
            java.lang.reflect.Field field = PlaybackControls.class.getDeclaredField("activeDialog");
            field.setAccessible(true);
            android.app.Dialog dialog = (android.app.Dialog) field.get(a.playbackControls);
            View row = findText(dialog.getWindow().getDecorView(), label);
            if (row == null) throw new AssertionError("line menu target missing");
            while (!row.isClickable()) row = (View) row.getParent();
            row.performClick();
        } catch (ReflectiveOperationException error) { throw new AssertionError(error); }
    }

    /** 混合直链和延迟解析线路，覆盖原有自动换回直链及旧解析覆盖的新选择 */
    private void verifyLineSwitch() throws Exception {
        boolean fullscreen = scenario.equals("playback-parser-fullscreen");
        runOnMainSync(() -> a.root.findViewWithTag("episode:线路一:1").performClick());
        Thread.sleep(1500);
        awaitDecodedVideo(false, 100);
        runOnMainSync(() -> localPlayer().seekTo(30000));
        Thread.sleep(700);
        if (fullscreen) {
            runOnMainSync(() -> findDescription(a.root, "横屏全屏").performClick());
            Thread.sleep(3000);
            runOnMainSync(() -> chooseFullscreenLine("线路二"));
        } else runOnMainSync(() -> a.root.findViewWithTag("detail-line-pill:line-2").performClick());
        Thread.sleep(4500);
        awaitDecodedVideo(fullscreen, 100);
        runOnMainSync(() -> {
            if (!"line-2".equals(a.activeLine.lineId())) throw new AssertionError("selected parser line reverted");
            if (a.activeLine.episodes.indexOf(a.activeEpisode) != 1) throw new AssertionError("switch lost episode number");
            MoviePlayer engine = fullscreen ? a.player : localPlayer();
            if (engine == null || !engine.isPlaying() || engine.getVideoWidth() != 640)
                throw new AssertionError("parser line not decoded");
            if (!fullscreen && engine.getCurrentPosition() < 30000) throw new AssertionError("inline switch lost progress");
            Log.i("ProductUiProbe", "CHECK delayed parser line kept and decoded");
        });
        // 连续请求线路二再立即改回线路一，等待旧请求结束后仍必须保留最后选择
        if (fullscreen) {
            runOnMainSync(() -> chooseFullscreenLine("线路二"));
            Thread.sleep(250);
            runOnMainSync(() -> chooseFullscreenLine("线路一"));
        } else {
            runOnMainSync(() -> a.root.findViewWithTag("detail-line-pill:line-1").performClick());
            runOnMainSync(() -> a.root.findViewWithTag("detail-line-pill:line-2").performClick());
            Thread.sleep(250);
            runOnMainSync(() -> a.root.findViewWithTag("detail-line-pill:line-1").performClick());
        }
        Thread.sleep(4000);
        runOnMainSync(() -> {
            if (!"line-1".equals(a.activeLine.lineId())) throw new AssertionError("late parser overwrote latest choice");
            Log.i("ProductUiProbe", "CHECK late parser ignored after subsequent switch");
        });
        if (fullscreen) {
            runOnMainSync(() -> chooseFullscreenLine("线路二"));
            Thread.sleep(4500);
            awaitDecodedVideo(true, 100);
            runOnMainSync(() -> a.onBackPressed());
            Thread.sleep(3000);
            awaitDecodedVideo(false, 100);
            runOnMainSync(() -> {
                if (!"line-2".equals(a.activeLine.lineId()) || MobileDetailScreen.getActiveDetailLineIndex() != 1)
                    throw new AssertionError("fullscreen return restored previous line");
                if (a.activeLine.episodes.indexOf(a.activeEpisode) != 1)
                    throw new AssertionError("fullscreen return restored previous episode");
                assertLocalVideoPlaying();
                Log.i("ProductUiProbe", "CHECK fullscreen parser line retained on portrait return");
            });
        } else {
            runOnMainSync(() -> a.root.findViewWithTag("detail-line-pill:line-2").performClick());
            Thread.sleep(4500);
        }
    }

    /** 按正式控件的无障碍名称触发播放操作 */
    private View findDescription(View root, String description) {
        if (description.equals(root.getContentDescription())) return root;
        if (root instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) root).getChildCount(); i++) {
            View found = findDescription(((ViewGroup) root).getChildAt(i), description);
            if (found != null) return found;
        }
        return null;
    }

    /** 使用内存详情与自制无声样片驱动正式详情、播放器和选集组件 */
    private void preparePlaybackDetail() {
        Cms.Site site = new Cms.Site(); site.key = "qa_fixture"; site.name = "测试内容";
        site.type = 1; site.api = "https://fixture.test";
        Cms.Video video = new Cms.Video();
        video.id = "r11-local-" + android.os.SystemClock.elapsedRealtime();
        video.title = "山海之间"; video.poster = "fixture://landscape";
        video.year = "2026"; video.area = "中国大陆"; video.remarks = "全24集";
        video.actor = "离线演示演职员";
        video.description = "这是一段用于检验播放详情布局的离线演示简介。旅人沿着山脉与海岸前行，记录不同城市的风景和故事。简介通过底部弹窗完整展示，关闭后仍停留在原来的选集位置。测试画面来自本地生成的无声样片。";
        for (int lineIndex = 1; lineIndex <= 2; lineIndex++) {
            Cms.Line line = new Cms.Line(); line.name = lineIndex == 1 ? "线路一" : "线路二";
            line.rawName = line.name; line.lineId = "line-" + lineIndex;
            for (int number = 1; number <= 24; number++) {
                Cms.Episode episode = new Cms.Episode(); episode.name = "第" + number + "集";
                episode.url = "file://" + new java.io.File(a.getFilesDir(), "r11-silent.mp4").getAbsolutePath();
                if (scenario.startsWith("playback-parser-") && lineIndex == 2)
                    episode.url = "fixture-episode-" + number;
                line.episodes.add(episode);
            }
            video.lines.add(line);
        }
        a.prefs.edit().putString(Prefs.PREFERRED_LINE, "线路一")
                .putInt(Prefs.PLAYER_ENGINE, scenario.equals("playback-fullscreen-return")
                ? PlaybackController.ENGINE_SYSTEM : PlaybackController.ENGINE_MEDIA3).commit();
        a.mobilePrefs().edit().putInt(Prefs.DETAIL_TAP_MODE, 0).commit();
        a.config = a.officialConfig = new Cms.Config(); a.config.sites.add(site);
        if (scenario.startsWith("playback-parser-")) {
            Cms.Parse parser = new Cms.Parse(); parser.name = "离线延迟解析"; parser.type = 1;
            parser.url = "http://127.0.0.1:18814/parse?url=";
            a.config.parses.add(parser);
        }
        a.open(new MainActivity.Screen(() -> a.detail(site, video, video)), true);
    }

    /** 故意阻塞海报补全，验证首批内容先出现，放行后剩余卡片全部出现 */
    private void prepareProgressiveHome() {
        Cms.Site site = new Cms.Site(); site.key = "r11-progressive"; site.name = "测试内容";
        site.type = 1; site.api = "https://fixture.test";
        a.config = a.officialConfig = new Cms.Config(); a.config.sites.add(site); a.homeData.clear();
        a.engines.put(site.key, new SourceEngine() {
            public String home() { return "{\"class\":[{\"type_id\":\"1\",\"type_name\":\"电影\"}],\"list\":[{\"vod_id\":\"first\",\"vod_name\":\"首批影片\"}]}"; }
            public String homeVideos() throws Exception {
                if (!enrichmentReady.await(30, TimeUnit.SECONDS)) throw new AssertionError("enrichment timeout");
                org.json.JSONArray videos = new org.json.JSONArray();
                for (int i = 1; i <= 24; i++) videos.put(new org.json.JSONObject()
                        .put("vod_id", "extra-" + i).put("vod_name", "补充影片 " + i).put("vod_pic", "fixture://poster"));
                return new org.json.JSONObject().put("list", videos).toString();
            }
            public String category(String id, int page) { return home(); }
            public String detail(String id) { return "{}"; }
            public String search(String query, int page) { return "{}"; }
            public boolean requiresExternalRuntime() { return false; }
        });
    }


    /** 仅测试 APK 使用内存响应，实际会话、Android Keystore 与页面仍走正式代码 */
    private void prepareAccountFixture() {
        try {
            android.content.Context context = getTargetContext();
            fixtureState = context.getSharedPreferences("r10-account-fixture", 0);
            com.pilipala.wjcms.CmsEncryptedAccountStore store = new com.pilipala.wjcms.CmsEncryptedAccountStore(
                    context, "https://mobile-account-fixture.invalid", new com.pilipala.wjcms.CmsEncryptedAccountStore.Cipher() {
                public String encrypt(String v) throws Exception { return SecureStorage.encrypt(v); }
                public String decrypt(String v) throws Exception { return SecureStorage.decrypt(v); }
            });
            if (scenario.equals("account-auto-register") || scenario.equals("account-auto-password")) {
                fixtureState.edit().clear().commit();
                for (String key : new String[]{"refresh", "install", "android-mobile_account_setup"}) store.write(key, "");
            }
            Class<?> factoryType = Class.forName("com.pilipala.wjcms.CmsAccountClient$ConnectionFactory");
            Object factory = java.lang.reflect.Proxy.newProxyInstance(factoryType.getClassLoader(), new Class[]{factoryType},
                    (proxy, method, arguments) -> new AccountConnection((java.net.URL) arguments[0]));
            java.lang.reflect.Constructor<?> constructor = com.pilipala.wjcms.CmsAccountClient.class.getDeclaredConstructor(
                    String.class, factoryType, com.pilipala.wjcms.CmsNoticeClient.ConnectionConfigurer.class,
                    com.pilipala.wjcms.CmsNoticeClient.ConnectionCloser.class);
            constructor.setAccessible(true);
            com.pilipala.wjcms.CmsAccountClient client = (com.pilipala.wjcms.CmsAccountClient)
                    constructor.newInstance("https://mobile-account-fixture.invalid", factory, null, null);
            fixtureAccount = new com.pilipala.wjcms.CmsAccountSession(client, store, "android-mobile", true);
            java.lang.reflect.Field field = CmsAccountScreen.class.getDeclaredField("session");
            field.setAccessible(true);
            field.set(null, fixtureAccount);
        } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
    }

    /** 模拟服务端只在内存返回固定测试会员，不创建真实账号或执行外部请求 */
    private final class AccountConnection extends javax.net.ssl.HttpsURLConnection {
        private final java.io.ByteArrayOutputStream payload = new java.io.ByteArrayOutputStream();
        private String response = "{}";
        private int status = 200;
        AccountConnection(java.net.URL url) { super(url); }
        public java.io.OutputStream getOutputStream() { return payload; }
        public int getResponseCode() throws java.io.IOException {
            String path = url.getPath();
            try {
                if (path.endsWith("/register") || path.endsWith("/login") || path.endsWith("/refresh-token")) {
                    if (path.endsWith("/register")) {
                        fixtureState.edit().putInt("registered", fixtureState.getInt("registered", 0) + 1).commit();
                        org.json.JSONObject input = new org.json.JSONObject(payload.toString("UTF-8"));
                        if (!"android-mobile".equals(input.optString("deviceType"))) throw new AssertionError("wrong platform");
                    }
                    if (path.endsWith("/refresh-token"))
                        fixtureState.edit().putInt("refreshed", fixtureState.getInt("refreshed", 0) + 1).commit();
                    response = "{\"memberId\":\"offline-account\",\"token\":\"fixture-access\",\"refreshToken\":\"fixture-refresh\"}";
                } else if (path.endsWith("/info")) {
                    response = "{\"id\":\"offline-account\",\"nick\":\"离线验收账号\"}";
                } else if (path.endsWith("/logout") || path.endsWith("/change-password")) {
                    status = 204;
                } else if (path.contains("/cinema/library/")) {
                    response = "{\"items\":[],\"totalCount\":0}";
                } else throw new AssertionError("Unexpected fixture path");
            } catch (org.json.JSONException e) { throw new java.io.IOException(e); }
            return status;
        }
        public java.io.InputStream getInputStream() throws java.io.IOException {
            return new java.io.ByteArrayInputStream(response.getBytes("UTF-8"));
        }
        public void disconnect() {} public boolean usingProxy() { return false; } public void connect() {}
        public String getCipherSuite() { return "fixture"; }
        public java.security.cert.Certificate[] getLocalCertificates() { return null; }
        public java.security.cert.Certificate[] getServerCertificates() { return null; }
        public java.security.Principal getPeerPrincipal() { return null; }
        public java.security.Principal getLocalPrincipal() { return null; }
    }

    private TextView findText(View root, String text) {
        if (!root.isShown()) return null;
        if (root instanceof TextView && text.contentEquals(((TextView) root).getText())) return (TextView) root;
        if (root instanceof ViewGroup) for (int i=0; i<((ViewGroup) root).getChildCount(); i++) {
            TextView found=findText(((ViewGroup) root).getChildAt(i), text);
            if (found!=null) return found;
        }
        return null;
    }

    private android.widget.EditText findInput(View root, String hint) {
        if (!root.isShown()) return null;
        if (root instanceof android.widget.EditText && hint.contentEquals(((android.widget.EditText) root).getHint()))
            return (android.widget.EditText) root;
        if (root instanceof ViewGroup) for (int i=0; i<((ViewGroup) root).getChildCount(); i++) {
            android.widget.EditText found=findInput(((ViewGroup) root).getChildAt(i), hint);
            if (found!=null) return found;
        }
        return null;
    }

    /** 只检查实际显示的文案，隐藏的通用版控件不计入产品页面 */
    private String visibleText(View view) {
        if (!view.isShown()) return "";
        StringBuilder text = new StringBuilder();
        if (view instanceof TextView) text.append(((TextView) view).getText()).append('\n');
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) text.append(visibleText(group.getChildAt(i)));
        }
        return text.toString();
    }
}
