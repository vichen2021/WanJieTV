package com.pilipala.marcomovie;

/** Offline checks for the built-in catalog settings rail and remote unlock sequence. */
public final class TvCmsSettingsChecks {
    public static void main(String[] args) {
        String[] titles = {"播放设置", "直播设置", "字幕与弹幕", "外观与遥控", "存储与缓存", "关于"};
        int[] indices = {1, 0, 2, 3, 4, 5};
        assert TvSettingsRegistry.CMS_CATEGORIES.size() == titles.length;
        for (int i = 0; i < titles.length; i++) {
            TvSettingsRegistry.CategorySpec spec = TvSettingsRegistry.CMS_CATEGORIES.get(i);
            assert spec.title.equals(titles[i]);
            assert spec.index == indices[i];
            assert TvSettingsRegistry.resolveCategoryIndex(spec.title) == spec.index;
            assert TvSettingsRegistry.specFor(spec.index, true) == spec;
            assert TvSettingsRegistry.specFor(spec.index, false).id.equals(spec.id);
            assert TvSettingsRegistry.resolveCategoryIndex(spec.navTag) == spec.index;
        }
        assert TvSettingsRegistry.specFor(0, false).title.equals("片源与直播");
        assert TvSettingsRegistry.resolveCategoryIndex("settings-developer") == 5;
        assert TvSettingsRegistry.resolveCategoryIndex("settings-advanced-playback") == 1;
        TvDeveloperUnlock unlock = new TvDeveloperUnlock();
        for (int i = 1; i <= 7; i++) assert unlock.tap(100L * i) == 7 - i;
        assert unlock.tap(800) == 6;
        assert unlock.tap(2800) == 5;
        assert unlock.tap(4801) == 6;
        assert unlock.tap(20) == 6;
        System.out.println("PASS CMS TV settings navigation and developer unlock");
    }
}
