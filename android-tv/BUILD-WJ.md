# 星汇 TV 二开包构建

除非用户明确授权变更，星汇影视 Android TV 的默认构建、兼容版、标准版和广告调试包只使用 ApexAdx 登记的 `com.bj.qmj.xh`。Java 和资源命名空间保持不变。Python 入口在签名前核对实际包名。调试签名与正式签名不同时不能覆盖安装。

日常优先交付 **星汇影视 TV 标准版**（Android 8 及以上，电视广告优先，可回退微信扫码）。老旧电视使用 **星汇影视 TV 兼容版**（Android 6 及以上，仅微信扫码）。安装包、构建记录与校验清单统一使用 `星汇影视TV-<版本号>-标准版` 或 `星汇影视TV-<版本号>-兼容版` 作为文件名主体。

在客户端仓库根目录运行 `python -B -X utf8 android-tv/tests/run_tv_package_checks.py` 可离线检查包名和交付命名。构建标准版使用 `--variant direct` 并传入广告 SDK 参数，完整命令见 [TV 广告接入与联调](ads/README.md)。构建兼容版使用 `python -B -X utf8 scripts/build_wj_android_tv.py --variant scan`。
必须提供 `MARCOMOVIE_SIGNING_KEY`（原 TV 签名文件），并配置原有 JDK、Android build-tools 与 NDK 环境。签名密码按既有 `MARCOMOVIE_KEY_PASSWORD` 配置传入，不写入仓库。

TV 常规包、二开包和广告联调包统一从 `cms-assets/wj_cms_origin.txt` 打入 `api.wjys.top` 的 HTTPS 地址（无换行、无 BOM），不读取 `WJ_CMS_ORIGIN`。二开入口在缺少签名文件时直接失败，并在打包后核对 APK 内的网关。

## 版本更新

调整 `edition-versions.json` 中的 TV 版本。单发兼容版使用 `--variant scan`，双包使用 `--variant both` 并传入广告构建所需参数。发布时复制各自签名产物旁的 JSON 中的 `extra` 对象到版本管理的「扩展信息」。双包使用同一个版本号，兼容版面向系统 API 23–25 和不能上报系统信息的旧客户端，标准版面向 API 26 及以上。只发兼容版时没有分流上限。两包共用包名，安装后相互覆盖。

TV 应用内更新仅接受不超过 128 MiB 的签名 APK。标准版在构建时压缩原生库，安装时由 Android 解压。检查设备剩余空间时要预留解压空间。

TV 0.7.20 起可提示普通更新、校验下载并拉起系统安装器。已发布的 131 和 133（标准版、兼容版）都使用旧下载协议。131 走浏览器，香港同源入口以 302 转至新加坡 `download.wjys.top`。133 应用内下载使用 `XinghuiTV-Updater`，香港入口须直接返回 APK 并支持续传。

当前源码在启动和手动检查时均发送 `downloadProtocol=1`，支持此协议的安装包尚未发布。应用内下载保留接口同源规则，另允许 `download.wjys.top`、`download-backup.wjys.top` 的 HTTPS 443 端口 `.apk` 直链，禁止凭据、查询串、片段和重定向。主源失败时可按同一 SHA-256 从备用源续传，完整文件校验失败后重新下载。浏览器入口仍限接口同源。

发布时先在「版本管理 → 下载配置」设置主下载域名、旧电视同源域名和可选备用域名。各源放置相同文件，两个下载地址可填写同一条 `/apk/` 或 `/download/` 下的相对路径。「存储位置」和「已接入 CDN」只作登记。回退前先把版本记录恢复为原同源完整链接，保留旧包。

发布前运行 `android-tv/tests/` 下的 `run_tv_package_checks.py`、`run_wjys_gateway_checks.py --offline` 和 `run_tv_cms_update_checks.py`。分别验证应用身份与分发信息、启动和手动检查、下载及验包。最后在电视上核对安装授权、取消重试、覆盖安装和升级后不再提示。

交付前在 Android TV 模拟器验证：源分类与影片加载、退出后重新登录、实际解码播放、收藏和观看进度、退出账号后的数据隔离，以及“我的”中的账号、服务导航和公告入口。保存 APK 哈希与截图，交付验证过的同一个文件。
