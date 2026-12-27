package com.pilipala.marcomovie;

import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/** 验证播放器显示名不改变播放地址、稳定标识或用户线路规则 */
public final class MobilePlayerDisplayNameChecks {
    private static int count;

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
        System.out.println("PASS " + (++count) + ": " + message);
    }

    /** 用公开协议构造影片，始终经过正式 JSON 解析入口 */
    private static Cms.Video read(String from, String urls, JSONArray rows) throws Exception {
        JSONObject video = new JSONObject().put("vod_id", "display-check").put("vod_name", "测试影片")
                .put("vod_play_from", from).put("vod_play_url", urls).put("vod_play_list", rows);
        return Cms.listing(new JSONObject().put("list", new JSONArray().put(video)).toString()).videos.get(0);
    }

    /** 运行协议兼容、重名版本和本地别名优先级检查 */
    public static void main(String[] args) throws Exception {
        JSONArray rows = new JSONArray()
                .put(new JSONObject().put("player_info", new JSONObject().put("from", "jsm3u8").put("show", " 极速播放 ")))
                .put(new JSONObject().put("player_info", new JSONObject().put("from", "bfzym3u8").put("show", "暴风播放")));
        Cms.Video video = read("jsm3u8$$$bfzym3u8",
                "正片$https://example.test/a.m3u8?x=1$2$jsm3u8$$$正片$https://example.test/b.m3u8", rows);
        check("极速播放".equals(video.lines.get(0).getDisplayName()), "旧协议和结构化名称并存时读取显示名称并去除空白");
        check("jsm3u8".equals(video.lines.get(0).name), "显示名称不覆盖解析编码");
        check("https://example.test/a.m3u8?x=1$2".equals(video.lines.get(0).episodes.get(0).url), "分集第三字段剥离仍按原编码且保留地址美元符号");
        check("暴风播放".equals(video.lines.get(1).getDisplayName()), "第二条名称与地址对应");
        List<Cms.Line> copied = PlaybackLineRules.applyToLines(video.lines, new JSONObject());
        check("极速播放".equals(copied.get(0).getDisplayName()), "线路规则复制后名称仍保留");
        check("jsm3u8".equals(copied.get(0).lineId()) && "jsm3u8".equals(copied.get(0).rawName()), "线路 ID 和原始编码保持不变");
        JSONObject alias = new JSONObject().put("aliases", new JSONObject().put("jsm3u8", "我的首选"));
        List<Cms.Line> renamed = PlaybackLineRules.applyToLines(copied, alias);
        check("我的首选".equals(renamed.get(0).getDisplayName()), "用户明确设置的别名优先");
        check("极速播放".equals(PlaybackLineRules.applyToLines(renamed, new JSONObject()).get(0).getDisplayName()), "清除用户别名后恢复服务器显示名称");

        // 同解析编码的多个版本按完整同序配对，不能折叠或串名。
        JSONArray versions = new JSONArray()
                .put(new JSONObject().put("player_info", new JSONObject().put("from", "co").put("show", "咖啡 · 版本 1")))
                .put(new JSONObject().put("player_info", new JSONObject().put("from", "co").put("show", "咖啡 · 版本 2")));
        Cms.Video dup = read("co$$$co", "正片$https://example.test/one.m3u8$$$正片$https://example.test/two.m3u8", versions);
        check("咖啡 · 版本 1".equals(dup.lines.get(0).getDisplayName()) && "咖啡 · 版本 2".equals(dup.lines.get(1).getDisplayName()), "同编码不同版本显示名准确配对");
        List<Cms.Line> duplicateIds = PlaybackLineRules.applyToLines(dup.lines, new JSONObject());
        check(!duplicateIds.get(0).lineId().equals(duplicateIds.get(1).lineId()), "同名版本继续拥有独立稳定标识");
        Cms.Video partial = read("co$$$co", "正片$https://example.test/one.m3u8$$$正片$https://example.test/two.m3u8", new JSONArray().put(versions.get(0)));
        check("co".equals(partial.lines.get(0).getDisplayName()) && "co".equals(partial.lines.get(1).getDisplayName()), "不完整的同名元数据不猜测版本归属");
        Cms.Video reordered = read("bfzym3u8$$$jsm3u8", "正片$https://example.test/b.m3u8$$$正片$https://example.test/a.m3u8", rows);
        check("暴风播放".equals(reordered.lines.get(0).getDisplayName()) && "极速播放".equals(reordered.lines.get(1).getDisplayName()), "不同顺序按唯一编码匹配");
        Cms.Video legacy = read("legacy", "正片$https://example.test/legacy.m3u8", new JSONArray());
        check("legacy".equals(legacy.lines.get(0).getDisplayName()), "旧接口没有名称时兼容原有名称");
        JSONArray onlyStructured = new JSONArray().put(new JSONObject().put("player_info",
                new JSONObject().put("from", "jsm3u8").put("show", "极速播放")).put("url", "正片$https://example.test/a.m3u8$jsm3u8"));
        Cms.Video structured = read("", "", onlyStructured);
        check("jsm3u8".equals(structured.lines.get(0).name) && "极速播放".equals(structured.lines.get(0).getDisplayName()), "纯结构化协议也区分编码与名称");
        check("https://example.test/a.m3u8".equals(structured.lines.get(0).episodes.get(0).url), "纯结构化协议第三字段仍能正确解析");
        System.out.println("PASS: " + count + " player display-name assertions");
    }
}
