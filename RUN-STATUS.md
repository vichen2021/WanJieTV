# MarcoMovie 客户端运行记录

更新：2026-11-09；仓库 https://github.com/Pilipala9919/MarcoMovie ，基线 82cffdd703b9d70bdfb86a17f877bdbdb00b3024。
工作目录：D:\Users\develop\wjys\Cms.App。已完成当前 Windows 环境可运行的客户端构建和播放验证；Apple 客户端保留环境阻塞。

| 客户端 | 本次构建 | 启动与功能 | 播放证据及边界 |
|---|---|---|---|
| Flutter Windows x64 | Release 0.5.2+52 | 已启动，配置导入、来源选择、列表、详情可交互 | HTTPS Sintel 样本识别 854×480 / 00:52，进度 00:16→00:44，截图有实际视频画面 |
| 原生 Android TV | 0.5.6 开发签名 APK，ARM32 | API30 x86 / ARM32 转译模拟器安装启动，配置、列表、详情通过 | 实际 Sintel 画面，播放器 00:01 /00:52，详情记录“已看完”；未验收实体电视 |
| 原生 Android 手机/平板 | 0.5.6 开发签名 APK，ARM64 | API36.1 模拟器安装启动，配置、列表、详情通过 | 本地 Sintel 实际画面，返回详情保存 00:52 历史；临时 1600×1000 /160dpi 平板布局已查看，现已恢复 1080×2400 /420dpi；不等同于平板真机验收 |
| Android Lite | 0.5.0 开发签名 APK | API36.1 模拟器安装启动，导入创享源、12站点、列表、详情通过 | 第一集实际播放，01:42→02:19 /22:54；未验收 Android 4.x 真机 |
| Flutter macOS | 未构建 | 环境阻塞 | Windows 无 macOS/Xcode，未获得可用远程 Mac |
| Flutter iOS/iPadOS | 未构建 | 环境阻塞 | 同上；还需 Apple 运行设备/模拟器及真机签名条件 |

未逐项验收所有来源、搜索行为、插件/JAR、字幕、音轨、投屏及长时间稳定性。没有修改受版本控制的产品源码，没有提交、推送或发布。

## 直接启动

当前 Windows 客户端保持打开；模拟器使用无窗口模式运行。手机和 Lite 共用 emulator-5554，切换启动即可。以下从仓库目录执行：

```powershell
.\Start-Clients.ps1 -Client Windows
.\Start-Clients.ps1 -Client Mobile
.\Start-Clients.ps1 -Client Lite
.\Start-Clients.ps1 -Client TV
```

脚本 Windows 分支复用正在运行的同路径进程。Android 分支重新安装本次 APK（-r 保留数据），仅允许 emulator-* 设备，再启动 Activity；默认 Mobile/Lite=emulator-5554，TV=emulator-5556，可用 -Serial 显式选择模拟器。TV 和手机包名相同，须分别使用这两个模拟器，避免相互覆盖。

模拟器关闭后，可在 Android Studio Device Manager 启动对应 AVD；也可从 PowerShell 启动可见窗口（不能同时占用已运行 AVD/端口）：

```powershell
$sdk='C:\Users\viche\AppData\Local\Android\sdk'
& "$sdk\emulator\emulator.exe" -avd Medium_Phone_API_36.1 -port 5554 -no-snapshot-save
& "$sdk\emulator\emulator.exe" -avd MarcoMovie_TV_API30 -port 5556 -no-snapshot-save -gpu swiftshader
```

两个命令会占用各自终端，请分别执行。当前 AVD 已运行，无需重复启动。关闭模拟器使用 adb -s emulator-5554 emu kill / adb -s emulator-5556 emu kill；关闭应用可直接关闭桌面窗口或在对应模拟器上执行 adb shell am force-stop 包名。包名为 com.pilipala.marcomovie，Lite 为 com.pilipala.marcomovie.lite。

## 产物

所有路径均在 D:\Users\develop\wjys\Cms.App 下：

| 产物绝对路径 | 字节数 | SHA256 |
|---|---:|---|
| D:\Users\develop\wjys\Cms.App\dist\MarcoMovie-0.5.2-windows-x64.zip | 71255264 | 8da1c0273a56006b89c18008bd059b36f07bd156941ce65b8feb539709b70dc3 |
| D:\Users\develop\wjys\Cms.App\dist\MarcoMovie-0.5.6-android-tv.apk | 36667480 | cb0aeba9187fb359be7fb8a54ba8a417bef19581ad45d84e7237ed3652ee5fa9 |
| D:\Users\develop\wjys\Cms.App\dist\MarcoMovie-0.5.6-android-mobile.apk | 63238802 | c0d2da203773eecbfdf39ea389ff0de68730ce3d50d9174b4733ab2bf0a0b793 |
| D:\Users\develop\wjys\Cms.App\dist\MarcoMovie-0.5.0-android-lite.apk | 332544 | 70f1e0fc073e7e0c94ade2750550c6d89c9e09db0800ecd40b469fc26816f5f4 |

Windows ZIP 含完整 Release 目录、DLL、data 和 Node 运行时，共81个文件，已检查 ZIP CRC。解压全部文件后双击 marco_movie.exe，不单独移动 exe。
当前未压缩目录：D:\Users\develop\wjys\Cms.App\flutter\build\windows\x64\runner\Release。
Android 签名及 zipalign 检查通过。构建时自动报告的 device_install_tested=false 等是构建阶段状态；之后运行结果以本文与独立证据为准。Lite 的旧别名 0.1.1-alpha 与新命名 APK 内容相同，以新命名为交付入口。

## 复现构建

已使用 Flutter 3.38.9 / Dart 3.10.8、VS Community 2026 C++、Java21、Android Build Tools35.0.0、NDK28.2.13676358 完成构建。Java 警告未阻塞构建。

```powershell
$env:MARCOMOVIE_JDK=$env:JAVA_HOME
$env:MARCOMOVIE_BUILD_TOOLS='C:\Users\viche\AppData\Local\Android\sdk\build-tools\35.0.0'
$env:ANDROID_HOME='C:\Users\viche\AppData\Local\Android\sdk'
$env:ANDROID_NDK_HOME=Join-Path $env:ANDROID_HOME 'ndk\28.2.13676358'
python -u -X utf8 scripts/build_android.py
python -u -X utf8 scripts/build_lite.py

Set-Location flutter
$flutter='D:\Users\develop\dev_software\flutter\bin\flutter.bat'
& $flutter create --platforms=windows --project-name=marco_movie .
python prepare_platform.py
& $flutter pub get
$cmake='D:\Program Files\Microsoft Visual Studio\18\Community\Common7\IDE\CommonExtensions\Microsoft\CMake\CMake\bin\cmake.exe'
& $cmake -S packages/quickjs_engine/native -B packages/quickjs_engine/native/build -DCMAKE_BUILD_TYPE=Release
& $cmake --build packages/quickjs_engine/native/build --config Release --parallel 4
& $flutter test
& $flutter build windows --release
Set-Location ..
python scripts/prepare_catpaw_runtime.py --platform windows --destination flutter/build/windows/x64/runner/Release/data/node
```

JAVA_HOME 为 D:\Program Files\Android\Android Studio\jbr。此前 flutter test 完整执行，327项通过。无需为本次运行任务升级依赖或清理已有编译警告。
构建日志绝对路径：D:\Users\develop\wjys\Cms.App\windows-build.log、android-build.log、lite-build.log。
构建报告：D:\Users\develop\wjys\Cms.App\android\build\build-validation.json、android\build\lite\build-report.json。

## 测试源和证据

证据目录：D:\Users\develop\wjys\Cms.App\tools\run-evidence。

- Windows：windows-https-playing.png（00:16）、windows-https-clock2.png（00:44及Sintel画面）、windows-final-detail.png、windows.stdout.log。
- TV：tv-playing.png（实际画面）、tv-progress1.xml（854×480 H.264/AAC、00:01/00:52）、tv-resume.xml（历史“已看完”）。后续尝试获取第二个时钟时 UI 自动化有 idle/服务注册错误，未将这些失败文件计作证据。
- 手机：mobile-frame-a.png、mobile-back.xml（00:52历史）、mobile-logcat.txt。
- 平板布局：tablet-home.png、tablet-player.png、tablet-state.xml；手机尺寸和密度已重置。
- Lite：lite-source-playing.png、lite-clock-now.xml（01:42/22:54）、lite-source-clock2.xml（02:19/22:54）。
- tv-crash.txt / mobile-lite-crash.txt 的记录为 UIAutomator 服务及 Google Play 服务问题，未见 MarcoMovie 包自身的 Java crash 记录；不据此承诺不存在其他错误。

已读取引用聊天“打包 tvbox-Swift IPA”（local / 01a1719c-95c8-7ce0-9175-0e2fe6003811）。本项目实际重测 https://ys.cxkjg.cn/api/provide/tvbox：Lite 成功导入并播放。其他端主要使用受控测试配置，未把引用聊天其他项目的结果算成本项目成果。

测试配置地址 http://127.0.0.1:18765/config.json，CMS为同服务/cms。样本为公开 Sintel trailer；当前CMS使用 https://media.w3.org/2010/05/sintel/trailer.mp4。标准 Python 服务仅绑定本机：

```powershell
python -u -m http.server 18765 --bind 127.0.0.1 --directory tools/run-evidence
```

当前服务已启动，PID在 tools/run-evidence/fixture.pid；模拟器已设置 adb reverse tcp:18765 tcp:18765。服务关闭后才需重启，启动脚本不负责创建该服务；使用创享 HTTPS 配置不依赖它。

Windows 早先本地 HTTP 样本播放失败，改用公开 HTTPS 后通过；具体 HTTP 失败原因未确诊。Lite 在 API36 拒绝明文HTTP，本次使用HTTPS通过；未扩大为修改明文策略或适配复杂Spider/JAR源。

## Apple 端下一步

需要一台可用 Mac + Xcode。届时按 flutter/README.md 准备 macOS/iOS 平台后构建并在 Mac/iOS模拟器分别验收；真机还需要设备及对应签名。当前没有 Apple 构建产物，未触发远程 CI，也未发布任何包。
