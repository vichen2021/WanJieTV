# 星汇 TV 二开包构建

星汇影视正式包名为 `com.bj.qmj.xh`。二开包使用 `python -X utf8 scripts/build_wj_android_tv.py`。
必须提供 `MARCOMOVIE_SIGNING_KEY`（原 TV 签名文件），并配置原有 JDK、Android build-tools 与 NDK 环境。签名密码按既有 `MARCOMOVIE_KEY_PASSWORD` 配置传入，不写入仓库。

TV 常规包、二开包和广告联调包统一从 `cms-assets/wj_cms_origin.txt` 打入 `api.wjys.top` 的 HTTPS 地址（无换行、无 BOM），不读取 `WJ_CMS_ORIGIN`。二开入口在缺少签名文件时直接失败，并在打包后核对 APK 内的网关。

交付前在 Android TV 模拟器验证：源分类与影片加载、退出后重新登录、实际解码播放、收藏和观看进度、退出账号后的数据隔离，以及“我的”中的账号、服务导航和公告入口。保存 APK 哈希与截图，交付验证过的同一个文件。
