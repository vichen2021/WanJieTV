# Android 手机 / 平板独立工程 (`android-mobile/`)

原生 Java 实现，最低 API 23，仅面向 Android 手机 / 平板（`armeabi-v7a` + `arm64-v8a`），与 `android-tv/` 完全分离、独立演进、互不同步。

- 构建命令：`python -X utf8 scripts/build_android_mobile.py`
- 版本清单：`android-mobile/edition-versions.json`
- 更新通道：`android-mobile`（应用包名保持 `com.pilipala.marcomovie`，通过 `EDITION=mobile` 与电视端隔离）
- 详细构建与测试命令见 [docs/BUILD.md](../docs/BUILD.md)。

未注入 `WJ_CMS_ORIGIN` 时，桌面名称保留 `Marco Movie`，没有默认订阅地址或内置内容列表。注入有效 HTTPS 网关的产品包显示「星汇影视」；桌面、启动和设置标题共用手机资源，不依赖联网、登录或广告开关，包名、版号和签名规则不随品牌变化。手机产品版从构建资源读取网关，使用后台平台键 `android-mobile`；包名与 `EDITION=mobile` 仅用于识别发行版，不代表账号、广告或发布授权。`src/main/assets` 包含运行库、拼音词典及对应许可，不含影视资源。

- 启动公告、强制更新、会员账号及会员片库走共享产品服务。强更优先于启动公告；无可用更新链接时提示回原下载渠道，不跳到通用版更新器。
- 游客收藏和进度留在此设备的独立片库，可离线查看、删除或清空。恢复中的会员会话需联网验证，不借用游客数据；能读到进度不代表片源可离线播放。
- 未开通手机广告。`adsEnabled` 和 `typeEnabled` 同时开启也不等于可投放，还需手机包与正式签名授权，以及匹配的服务商、SDK 和广告位。当前不拉取广告、不展示激励入口，不走旧微信奖励流程。

### 本地行为回归

正式手机脚本在 `javac` 成功后，将同一条编译类路径（Android SDK 加锁定依赖）写为 UTF-8 的 `android-mobile/build/javac-classpath.txt`。它与 `android-mobile/build/classes/` 属于同一次构建，不随安装包分发。已有构建无需再次编译应用，直接从代码树运行：

```powershell
python -B -X utf8 android-mobile/tests/run_mobile_product_checks.py `
  --scratch $env:TEMP --classes "$Mirror/android-mobile/build/classes" `
  --classpath-file "$Mirror/android-mobile/build/javac-classpath.txt" --jdk $env:JAVA_HOME
```

`$Mirror` 为本次编译镜像的绝对路径；先将 `TMP`、`TEMP`、`TMPDIR` 指向仓库外的工单临时目录，并设置 `PYTHONDONTWRITEBYTECODE=1`。JVM 回归不启动 Android 设备、不发产品 HTTP 请求，也不请求或模拟广告。联调应使用 `.invalid` 网关和独立开发签名，不得将联调包用作商店发布或同包覆盖正式版。
