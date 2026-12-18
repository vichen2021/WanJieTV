# 星汇 TV 二开包构建

星汇影视正式包名为 `com.bj.qmj.xh`。二开包使用 `python -X utf8 scripts/build_wj_android_tv.py`。
必须提供 `WJ_CMS_ORIGIN`（已联调的 HTTPS 后端地址）和 `MARCOMOVIE_SIGNING_KEY`（原 TV 签名文件），并配置原有 JDK、Android build-tools 与 NDK 环境。签名密码按既有 `MARCOMOVIE_KEY_PASSWORD` 配置传入，不写入仓库。

该入口在缺少后端地址或签名文件时直接失败，并在打包后校验 APK 内的后端地址。上游 `build_android_tv.py` 仍可生成不连接 CMS 的通用包，不能用它的无配置默认值交付二开客户端。

交付前在 Android TV 模拟器验证：源分类与影片加载、退出后重新登录、实际解码播放、收藏和观看进度、退出账号后的数据隔离，以及“我的”中的账号、服务导航和公告入口。保存 APK 哈希与截图，交付验证过的同一个文件。
