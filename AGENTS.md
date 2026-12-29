# Marco Movie 仓库开发规范

## Android 电视端与手机端彻底分离规则（强制）

`android-tv/` 与 `android-mobile/` 是两个**完全独立、互不同步、各自演进**的原生 Android 工程，严禁再合并回单一 `android/` 目录：

1. **目录边界（各做各的，绝不互同步）**：
   - **Android 电视端（TV / 盒子）**：仅修改 `android-tv/`，版本清单位于 `android-tv/edition-versions.json`，构建脚本为 `scripts/build_android_tv.py`（仅编打 32 位 `armeabi-v7a`），测试位于 `android-tv/tests/`。
   - **Android 手机 / 平板端**：仅修改 `android-mobile/`，版本清单位于 `android-mobile/edition-versions.json`，构建脚本为 `scripts/build_android_mobile.py`（编打 `armeabi-v7a` + `arm64-v8a`），测试位于 `android-mobile/tests/`。
   - **Android Lite（API 14+）**：位于 `lite/`，版本清单位于 `lite/edition-versions.json`，构建脚本为 `scripts/build_lite.py`。
   - **禁止跨端同步**：除非用户明确提出「同时改两端」，否则修改 `android-tv/` 时不得顺带改动 `android-mobile/`，修改 `android-mobile/` 时也不得顺带改动 `android-tv/`。两端 UI、交互、设置项、功能节奏与版本号完全各自独立。

2. **包名、签名与更新隔离**：
   - **电视端**：除非用户明确授权变更，所有星汇影视 Android TV 应用（含标准版、兼容版、测试、调试和正式版）只能使用 ApexAdx 登记的包名 `com.bj.qmj.xh`。保留原正式签名。Java 和资源命名空间仍为 `com.pilipala.marcomovie`。
   - **TV 版本命名与选择**：交付文件、下载链接、发布说明和用户沟通统一使用「星汇影视 TV 标准版」和「星汇影视 TV 兼容版」。文件名为 `星汇影视TV-<版本号>-标准版.apk` 或 `星汇影视TV-<版本号>-兼容版.apk`。直看、扫码仅描述观看广告的方式。
     - **标准版**（`direct`）为日常首选，支持 Android 8 及以上。优先在电视上观看 ApexAdx 广告，失败时按配置回退微信扫码。
     - **兼容版**（`scan`）支持 Android 6 及以上，仅提供微信扫码激励。双包更新时，Android 6–7 和无法上报系统信息的旧客户端分发兼容版，Android 8 及以上分发标准版。由系统自动匹配，无需用户选包。
     - 保留构建参数和更新协议中的 `direct`、`scan`，两版共用包名、版本号和签名，不能并装。
   - **手机端**：保持包名 `com.pilipala.marcomovie` 与原正式签名不变。
   - 两端通过 `AndroidManifest.xml` 中的 `com.pilipala.marcomovie.EDITION`（`tv` / `mobile`）与独立更新通道（`updates/android-tv.json` / `updates/android-mobile.json`）严格隔离，严禁混发或跨通道覆盖。

3. **跨平台公共层约束**：
   - `shared/script-host/`（`python-host` / `js-host` / `python-native`）服务于 Flutter / iOS 与跨平台单测；`android-tv/src/main/assets/` 与 `android-mobile/src/main/assets/` 各自保留独立副本，互不耦合。
   - 改动 `shared/java/` 时必须保持 API 14+ 兼容（因为 `lite/` 也编译 `shared/java/`），且仅放真正跨端通用的底层修复。

4. **独立验证命令**：
   - TV 端：`python -X utf8 scripts/build_android_tv.py` + `android-tv/tests/run_*.py`。可单独运行 `python -X utf8 android-tv/tests/run_tv_package_checks.py` 离线核对包名和版本命名，标准版和兼容版见 [TV 构建说明](android-tv/BUILD-WJ.md)。
   - 手机端：`python -X utf8 scripts/build_android_mobile.py` + `android-mobile/tests/run_*.py`
   - 通用守卫：`python -X utf8 scripts/check_public_content.py`、`python -X utf8 scripts/sync_readme_versions.py --check`

## macOS 桌面端独立目录规则（强制）

`macos/` 是**独立于 `flutter/` 的 macOS 桌面端工程目录**，与 `flutter/`（Windows / HarmonyOS）彻底解耦、各自演进、严禁互同步：

1. **目录与版本边界**：
   - **macOS 桌面端**：仅修改 `macos/`，版本清单位于 `macos/edition-versions.json`，CI 构建由 `.github/workflows/build-multiplatform.yml` 的 `build-macos` 任务驱动（`working-directory: macos`），更新通道为 `updates/macos.json`。
   - **其他 Flutter 端（Windows / HarmonyOS）**：位于 `flutter/`，版本清单位于 `flutter/edition-versions.json`。
   - **禁止跨端同步**：除非用户明确要求「同时改动 macOS 与其他 Flutter 端」，否则修改 `flutter/` 时不得顺带修改 `macos/`，修改 `macos/` 时也不得顺带修改 `flutter/`。

2. **独立验证命令**：
   - macOS Runner 回归：`python -X utf8 -m unittest discover -s macos -p "test_*.py"`
   - macOS Dart 分析与测试：在 `macos/` 下运行 `flutter pub get`、`flutter analyze --no-fatal-infos --no-fatal-warnings`、`flutter test`
   - macOS 成品验包：`python -X utf8 scripts/verify_macos_candidate.py --app <MarcoMovie.app> --flutter-dir macos`
   - 通用守卫：`python -X utf8 scripts/check_public_content.py`、`python -X utf8 scripts/sync_readme_versions.py --check`、`python -X utf8 scripts/test_readme_sync.py`

## iOS / iPadOS 原生客户端独立目录规则（强制）

`ios/` 是**完全独立于 `flutter/`、`macos/`、`tvos/`、`android-tv/`、`android-mobile/` 与 `lite/` 的原生 Swift / UIKit + C/ObjC++ iOS / iPadOS 客户端工程目录**，各自演进、严禁互同步：

1. **目录、包名与版本边界**：
   - **iOS / iPadOS 原生端**：仅修改 `ios/`，保持包名 `com.pilipala.marcoMovie` 不变（保证老用户可无缝覆盖升级且保留本地配置与收藏），版本清单位于 `ios/edition-versions.json`，更新通道为 `updates/ios.json`。
   - **禁止跨端同步**：除非用户明确要求「同时改动 iOS 与其他端」，否则修改 `ios/` 时不得顺带改动 `flutter/`、`macos/`、`tvos/`、`android-tv/`、`android-mobile/` 或 `lite/`。

2. **构建脚本与双模式 / 双工具链约束**：
   - 工程生成与资源同步：`ios/prepare_ios.py` 同时支持：
     - **完整设备构建模式**：按传入的暂存目录开启 `MARCO_HAS_CPYTHON`、`MARCO_HAS_CATPAW`、`MARCO_HAS_MPV` 并链接/嵌入 `Python.framework`、`NodeMobile.framework` 与 `Mpv.framework` 全套运行时。
     - **轻量模拟器模式（`--light-simulator`）**：不定义上述 3 个重型宏，仅编译 `CQuickJS` + 纯 Swift 与桩 ObjC++ 桥接，适配 8GB M1 Mac 快速本地迭代与 CI 模拟器 UI 验证。
   - **双工具链 CI 构建**：同时维护 Xcode 26（`--min-ios 15.0`，iOS 26 Liquid Glass SDK）与 Xcode 16（`--min-ios 14.0` 兼容构建，自动注入 `-Wl,-no_fixup_chains` 与 `-fno-objc-msgsend-selector-stubs`）。
   - **严格 Mach-O 验包与打包**：`ios/patch_ios_ipa.py` 清理 `.dSYM`、裁剪 fat 二进制至 `arm64`、严格核验所有 Mach-O 的 `LC_BUILD_VERSION` / `LC_VERSION_MIN_IPHONEOS` 与 `Info.plist`（严禁篡改 `minos`），使用 TrollStore entitlements 临时签名并打包 `.ipa`。

3. **独立验证命令**：
   - 工程与脚本回归：`python -X utf8 -m unittest discover -s ios -p "test_*.py"`（或 `python -X utf8 ios/test_ios_project.py`）
   - 核心单测（macOS）：`python -X utf8 ios/prepare_ios.py --light-simulator` 后在 `ios/` 下运行 `swift test`
   - 模拟器验证（macOS）：`python -X utf8 ios/run_ios_simulator_verify.py`
   - 成品验包：`python -X utf8 ios/patch_ios_ipa.py <MarcoMovieIOS.app> --min-ios <15.0|14.0> --expected-version <ver> --expected-build <build> --ipa <out.ipa>`
   - 通用守卫：`python -X utf8 scripts/check_public_content.py`、`python -X utf8 scripts/sync_readme_versions.py --check`、`python -X utf8 scripts/test_readme_sync.py`

## 默认开发分支（2026-12-07 用户更新）

- `wj2` 为客户端长期二次开发分支；日常开发、打包、验收和上线均以 `wj2` 的确定提交为依据。
- 临时功能分支从 `wj2` 创建，完成后合入 `wj2`。
- `main` 只用于快进同步上游 MarcoMovie；需要接收上游更新时，将 `main` 合入 `wj2`，保留二开历史。
- `wj2` 主工作区：`D:/Users/develop/wjys/Cms.App`。开始修改前检查分支与工作区状态，保留已有未提交改动。根仓库 `wjys` 的分支不受本规则影响。

## 客户端安全策略（2026-12-08）

- 客户端按公开源码管理，假设调用方可修改客户端、绕过界面并直接请求 API。登录、会员权益、受保护资源、奖励与数据归属均由服务端裁决。
- 界面隐藏、包名、设备标识、User-Agent 及内置共享密钥不构成授权依据；内容入口限制只属于产品交互规则。
- 禁止在源码、资源、安装包、日志或备份中包含服务端签名密钥、后台凭据、上游主密钥和发布私钥。用户会话使用安全存储，CMS 凭据不得传给第三方脚本或媒体服务。
- 所有下发配置、脚本和播放地址均视为可被用户获取；受保护资源须服务端授权，不能依赖客户端保密。
- 发布须检查源码、Git 历史与产物中的秘密，验证越权、令牌撤销和第三方请求隔离。未修复的认证绕过、越权和秘密泄露阻断发布。
- 本仓库安全边界见 `SECURITY.md`；在星汇完整工作区开发时同时遵循父项目 `.docs/安全策略.md`。这些要求不代表当前代码已经通过安全验收。
