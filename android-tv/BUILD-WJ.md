# 星汇 TV 二开包构建

除非用户明确授权变更，星汇影视 Android TV 的默认构建、扫码包、直看包和广告调试包只使用 ApexAdx 登记的 `com.bj.qmj.xh`。Java 和资源命名空间保持不变。Python 入口在签名前核对实际包名。调试签名与正式签名不同时不能覆盖安装。

在客户端仓库根目录运行 `python -B -X utf8 android-tv/tests/run_tv_package_checks.py` 可离线检查包名约束，无需生成安装包。准备好 TV 构建工具链和原签名环境后，用 `python -B -X utf8 scripts/build_wj_android_tv.py --variant scan` 构建扫码包。直看及广告调试流程见 [TV 广告接入与联调](ads/README.md)。
必须提供 `MARCOMOVIE_SIGNING_KEY`（原 TV 签名文件），并配置原有 JDK、Android build-tools 与 NDK 环境。签名密码按既有 `MARCOMOVIE_KEY_PASSWORD` 配置传入，不写入仓库。

TV 常规包、二开包和广告联调包统一从 `cms-assets/wj_cms_origin.txt` 打入 `api.wjys.top` 的 HTTPS 地址（无换行、无 BOM），不读取 `WJ_CMS_ORIGIN`。二开入口在缺少签名文件时直接失败，并在打包后核对 APK 内的网关。

交付前在 Android TV 模拟器验证：源分类与影片加载、退出后重新登录、实际解码播放、收藏和观看进度、退出账号后的数据隔离，以及“我的”中的账号、服务导航和公告入口。保存 APK 哈希与截图，交付验证过的同一个文件。
