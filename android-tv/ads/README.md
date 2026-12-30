# 星汇影视 Android TV 广告接入与联调

## 正式双构建与激励兜底

当前 TV 发行入口为 `scripts/build_wj_android_tv.py`，复用同一 TV 源码、版本清单、包名和原签名：

| 构建参数 | 最低系统 | 激励渠道 | 交付文件 |
| --- | --- | --- | --- |
| `--variant direct` | Android 8 / API 26 | 默认 TV 直看，失败时按配置转扫码 | `星汇影视TV-<版本号>-标准版.apk` |
| `--variant scan`（脚本默认） | Android 6 / API 23 | 微信扫码 | `星汇影视TV-<版本号>-兼容版.apk` |
| `--variant both` | 分别为 API 23 / 26 | 同时生成上述两个包 | 两套 APK、校验值和构建记录 |

Android 8 及以上优先使用标准版。Android 6–7 和无法上报系统信息的旧客户端分发兼容版。兼容版也能在新系统运行，但不含广告 SDK，不显示 TV 直看入口。两包包名相同，不能并装。双包更新由系统自动匹配。构建命令不会发布更新配置。

后台在「App 模块 → 广告管理」独立启用 Android TV 的 `apexadx` 直看位、`wechat` 星汇助手扫码位和 `rocom` 扫码位。TV 先按账号、有效会员组及广告位豁免规则判断是否需要观看激励。广告总开关或所有激励位关闭时不触发播放前激励。

扫码时服务端优先选择星汇助手。星汇尚未配置或无法生成小程序码时，若已启用 Rocom 并配置合作方服务，服务端可用同一会话切换到 Rocom 小程序。仅启用 `rocom` 扫码位也可进入扫码。出码时统一显示「微信扫码，看广告领取会员」，下方提示「在手机上看完广告，会员时长自动同步到本电视」。创建和取码的单次读取上限为 40 秒，重试沿用原请求号。

标准版正式直看记录 `PlaybackReward` 场景。仅 SDK 明确返回 `9902` 且提示无广告返回时，在同一会话中等待 1.5 秒补载一次，沿用 15 秒总限时。再次失败转入已有兜底流程，预览、主动取消和已展示的广告不补载。

准备出码时 TV 发送 `preferQrLink=true`。Member 在建单响应的 `qrUrl` 返回短期 HTTPS 链接，TV 使用 ZXing 本地绘制黑白二维码。扫码直达使用已发布的 `QrCodeBaseUrl` 加 32 位场景值，Rocom 关闭 `UseUrlLink`，小程序从微信 `q` 参数读取原网址。微信 URL Link 可能显示「打开小程序」确认页，不能用它替代直达链接。未取得链接时仍显示 Rocom 随单图片或单独获取星汇小程序码。手机回报失败或过期时撤下旧码，允许重新扫码、退出或确认使用月额度，失败本身不发奖也不扣次。

手机打开后，TV 收到 `pending` 和 `scanned=true`，原位隐藏二维码，显示「扫码成功」和「正在获取观看结果」。弹窗左侧「退出播放」直接取消本次播放，不扣次数。右侧「不方便观看」进入跳过确认。选择「继续观看」仍等待原会话。每次查询从请求开始计时，正常约 1 秒一次，慢请求返回后至少间隔 250 毫秒，网络异常后等待 2 秒。确认完播到账后先通知播放器续播，会员资料随后刷新。

| 已启用的激励位 | Android 6/7 或兼容版 | Android 8 及以上标准版 |
| --- | --- | --- |
| 直看和扫码 | 提示微信扫码 | 自动启动直看，失败后打开扫码页 |
| 仅直看 | 提示扫码尚未配置 | 自动启动直看，失败后可重试直看或退出 |
| 仅扫码 | 提示微信扫码 | 提示微信扫码 |

直看启动、初始化、加载、展示或播放失败以及超时、无填充均按上表处理。转扫码时复用已有直看请求号，保留服务端奖励组、时长及原有效期。扫码与晚到的直看回调最多发一次奖励。渠道失败不扣月次数、不自动赠送会员。主动返回仍提示是否使用月额度，只有用户确认且服务端发奖成功才继续播放。

扫码奖励由服务端广告位配置。计划在星汇助手上线时设置「星汇影视 VIP」24 小时（1440 分钟）。客户端不自行发奖或修改时长。离线回归可运行 `python -X utf8 android-tv/tests/run_tv_reward_gate_checks.py`。

准备好原 TV 签名环境和既有 Android 构建工具后，在仓库根目录运行；`--ads-out` 必须是任务临时目录中的新目录：

```powershell
python -B -X utf8 scripts/build_wj_android_tv.py --variant both --ads-sdk $sdk --ads-out $out --gradle $gradle
```

其中 `$sdk` 为已核验 SDK ZIP，`$out` 为临时输出目录，`$gradle` 为 Gradle 8.14 可执行文件。签名仍由 `MARCOMOVIE_SIGNING_KEY`、`MARCOMOVIE_KEY_PASSWORD` 和既有签名校验环境提供，不写入 Gradle 文件。脚本先重建 API 23 基包，再准备对应资源并执行 `-PproductionTv=true assembleRelease`；标准版不使用 Debug 签名，完成后核对两包签名、包名、版本、最低系统、ABI 和网关资源。以下联调章节中的 Debug 构建仍供单独排查使用。

`ads` 分支在电视端增加独立的 Debug 构建。安装 `xinghui-tv-ads-debug.apk` 后，启动后进入电视首页。在设置中连续按 7 次「版本号」，进入「开发者选项 → 广告联调」。按方向键选择广告位，按确认发起请求，按返回回到设置。调试包与 TV 常规包统一使用 `api.wjys.top`。用专用测试会员联调，避免更改真实用户权益。

## 接入范围

现有电视端使用原生 Java。构建示例使用原生 `ApexAdx_2.3.0.zip`，也可将命令中的文件名换成 `flutter_sdk_2.3.0.zip`。两份包中的 22 个 AAR 与 3 份 XML 已逐个比对，SHA-256 全部相同。`prepare.py` 校验压缩包后提取 22 个 AAR 和两份 Provider 路径 XML，保留电视端现有网络安全配置。无需安装 Flutter。2.3.0 全套 AAR 一起升级，AndroidX 工程启用 Jetifier 转换旧 Support FileProvider 依赖。Gradle 负责合并广告组件、资源与依赖。API 26 标准版构建引用本目录，API 23 兼容版、手机端和其他客户端不引入该 SDK。

## 星汇影视 Android 正式广告资料

2026-12-17，星汇影视在 ApexAdx 登记的 Android 包名为 `com.bj.qmj.xh`，厂商 APP ID 为 `85682`。在 CMS 的「App 模块 → 广告管理 → 广告平台」中，服务商填写 `ApexAdx`，初始化 ID（`InitId`）填写 `85682`。应用 ID（`AppId`）沿用 CMS 内部应用编号。五个广告位均已由厂商审核通过，审核状态来自本次提供的资料。

| 厂商广告位名称 | 正式广告位 ID | CMS 广告平台字段 | 广告位类型 `AdType` | 审核状态 |
| --- | --- | --- | --- | --- |
| 星汇影视_开屏广告 | `8741692753957596` | `SplashAdId` | 5 | 审核通过 |
| 星汇影视_激励视频广告 | `5572497617152706` | `RewardVideoAdId` | 4 | 审核通过 |
| 星汇影视_插屏广告 | `4283325587771751` | `InterstitialAdId` | 3 | 审核通过 |
| 星汇影视_banner广告 | `2937366716351076` | `BannerAdId` | 1 | 审核通过 |
| 星汇影视_信息流广告 | `5994498596444663` | `FeedAdId` | 2 | 审核通过 |

在广告位管理中将五种类型分别绑定到同一应用下的上述广告平台。广告位 ID 按字符串原样录入。验收时逐项核对 `app/ad/config?platform=android-tv` 返回的 `initId`、`adType` 和 `placementId`。接口按租户和平台选择广告位，不按 APK 包名区分测试和正式配置。同一租户的同一 TV 请求范围内不要同时启用两套编号。

本次资料不含正式验奖 `SecurityKey`。启用激励奖励前，在对应广告平台的 `SecretKey` 字段配置密钥并核对厂商回调地址。密钥仅保存在服务端。本次资料更新未写入线上 CMS，未开启投放。

## Android 测试资料与联调入口

广告调试包与正式包使用同一个 ApexAdx 登记包名 `com.bj.qmj.xh`。下表和初始化 ID `68758` 仅作 CMS 测试资料，使用前需确认厂商允许该登记包名联调。客户端从 CMS 读取编号，没有本地默认值。由于合并的 libmpv AAR 要求 API 26，调试包适用 Android 8.0 及以上、支持 `armeabi-v7a` 的设备。

| 联调入口 | Android 测试位 | 请求与展示 | 关闭及校验 |
| --- | --- | --- | --- |
| 激励视频 | `4892299192457961` | `ApexAdxReward.loadRewardAd()` 成功后调用 `show` | 有效 `onVideoRewarded` 提交交易号，会员服务确认后才显示到账 |
| 开屏 | `9592263883187650` | `ApexAdxSplash.loadAndShow` 使用独立全屏容器 | 请求限时 5 秒，SDK 清空容器不影响首页 |
| 插屏 | `1322843814989988` | `ApexAdxInterstitial.loadInterstitialAd()` 成功后调用 `show` | 关闭后回到联调菜单 |
| 信息流 | `4925683452661718` | `ApexAdxNativeAd` 每次请求一条模板素材，按屏宽传入 dp | 处理不感兴趣，分别释放素材与请求。自渲染素材只提示类型 |
| Banner | `3977856742144009` | `ApexAdxBanner.loadBannerAd` 成功后指定底部 90dp 高度 | 退出调用 `destroyAd()` |

`TvAdsActivity` 处理焦点和返回结果。选定广告位后，`TvAdPreview` 用 Application 异步初始化 `ApexAdx`。初始化前开启 SDK 调试，收到成功回调后按页面勾选设置个性化推荐（默认关闭）并加载，激励使用会员服务生成的一次性会话标识，其余请求不传账号。未展示时，除开屏外各位限时 15 秒。返回会销毁本次广告对象。应用不记录交易号或完整错误消息。

## 在 CMS 配置测试广告

1. 在测试环境部署包含本次改动的网关、App、Member 及管理前端。三处服务的 `wjys-app` 注册应指向同一 `wjys` 产品及租户，开通 App 和 Member，配置会员服务访问 App 的 `app.rewards.read` 权限。
2. 在 App 模块的广告管理中新增广告平台，内部应用 ID 填当前应用的编号，平台选择 Android TV，服务商填 `ApexAdx`，初始化 ID 填 `68758`，将「Android 测试资料与联调入口」表内的五个编号填入对应字段。开启启用和状态开关。厂商验奖 SecurityKey 只填入测试后台的 `SecretKey`，不要放进 APK、截图或请求示例。
3. 在广告位管理中按类型创建五条记录，使用同一内部应用 ID，选择上述广告平台，填写唯一标识、名称和展示位置，设置为 Android TV，启用且状态有效。使用无用户分组限制的广告位。SDK 位不要求上传图片。激励位选择时长奖励，配置正数时长、单位和有效会员组。勾选「仅限 VIP 领取」后只有会员有效期未过期的账号可以创建领取会话。
4. 客户端每次进入预览向 `GET /api/public/products/wjys/app/ad/config?platform=android-tv` 发送 `X-CMS-Client: wjys-app`。同类型选第一条配置完整的 ApexAdx 广告位。服务端依次优先 Android TV、全部 Android、全平台，同级按排序值和广告位 ID 升序。返回 `slotId`、`adType`、`provider`、`initId`、`placementId` 及原素材字段。启动请求仍使用 `includeAds=false`。

## 激励会话与回调

部署新 Member 前，按目标租户的数据库配置备份后显式执行 Member 宿主的 `migrate` 命令。核对 `MemberRewardedVideoSession` 新增可空列 `ApexSlotId`、`ApexPlacementId`、`ApexTransactionHash`、`ApexClientHash` 以及唯一索引 `ux_reward_apex_transaction`。正常启动不自动迁移。保留原 Rocom 会话和未绑定平台的历史奖励规则。

在厂商控制台给激励位配置测试网关 HTTPS 源地址，拼接以下 GET 路径。代理和访问日志须隐藏回调查询参数。

```text
/api/public/products/wjys/member/rewarded-video/apex/callback?cmsClient=wjys-app&userId={{USER_ID}}&transId={{TRANS_ID}}&sign={{SIGN}}&extrainfo={{EXTRAINFO}}&placementId={{PLACEMENT_ID}}
```

- 先从电视首页登录测试会员，设备游客不能领取。选择激励后，客户端携带会员令牌向 `POST /api/public/products/wjys/member/rewarded-video/apex/sessions` 提交 `requestId`、`slotId`、`placementId`。服务端按配置保存奖励快照，返回有效期 15 分钟的随机 `userId` 供 SDK 使用。
- 正式直看收到 `onVideoRewarded` 且 `isReward()` 为真、交易号非空时，立即交回原账号的本集播放任务。同集恢复沿用本次结果，下一集重新检查会员权益。单独收到播放结束或关闭事件不能放行。
- 账号队列在后台向 `POST /api/public/products/wjys/member/rewarded-video/apex/confirm` 提交原 `requestId` 和 `transId`。待确认或请求失败时最多再试两次，间隔 1.2 秒。启动恢复登录后可补交最近一笔仍在有效期内的同账号记录。只有服务端确认到账才刷新会员资料，开发者联调页仍显示实际验奖结果。
- 厂商回调经网关验证产品和租户。App 服务按广告位密钥校验 `hex(SHA256(UTF8(SecurityKey + ":" + transId)))`。回调直接返回 `{"isValid":true}` 或 `{"isValid":false}`，成功表示厂商交易已受理。会员服务核对双方交易摘要，一致后在事务中延长会员有效期。同一交易只能使用一次，播放结束和关闭事件均不触发发奖。

## 复现构建

准备 JDK 21、Gradle 8.14、Android SDK 36 和 build-tools 35，设置 `ANDROID_HOME`。先按 TV 原有流程准备匹配版本的 `android-tv/build/unsigned.apk`、`tools/java-dependencies`。此处复用基包内的脚本资源和播放动态库，Java 源码取当前检出版本。基包依赖或资源变更后先重建基包。

在客户端仓库根目录执行。`$docs` 指向当前工单附件目录，`$sdk` 指向已归档的原生 ZIP。首次运行时为 `prepare.py` 指定一个空的新目录，后续只改页面时可直接执行 Gradle 命令。

```powershell
$docs = Read-Host '输入工单 docs 的绝对路径'
$sdk = Read-Host '输入 ApexAdx_2.3.0.zip 的绝对路径'
$out = Join-Path $docs '_tmp/tv-ads'
python -B -X utf8 android-tv/ads/prepare.py $sdk $out
gradle -p android-tv/ads --no-daemon --project-cache-dir "$out/cache" "-PadsDir=$out" --no-problems-report --max-workers=4 assembleDebug
adb install -r "$out/build/outputs/apk/debug/xinghui-tv-ads-debug.apk"
```

`assembleDebug` 和 `assembleRelease` 的包名均固定为 `com.bj.qmj.xh`，构建参数不提供包名切换。发起请求前确认 TV 网关下发厂商允许联调的应用 ID 和对应广告位。调试签名不能覆盖安装签名不同的同名应用。

## CMS App 广告错误日志

广告和片源共用 `android-tv/cms-assets/wj_cms_origin.txt`，由 Gradle 打入联调包，不再传 `--cms-origin`。

菜单显示「错误将尝试上报 CMS」时，选择一次广告，发生错误后用 `adb logcat -s AppAdError` 查看本地记录及上报结果。远端写入为后台单次尝试，无离线补传。主动退出、关闭、未获得奖励和暂不支持的自渲染素材不计入错误。

- 公开请求 `POST /api/public/products/wjys/app/app-ad-error`，请求头 `X-CMS-Client: wjys-app`，使用 JSON，无会员令牌。网关转发到 `POST /api/app/app/app-ad-error`。产品及租户由服务端的公开客户端映射决定。客户端可匿名上报，日志仅用于诊断，不能作为发放奖励或结算的依据。
- `204` 表示 App 服务接收成功。字段错误返回 `400`，未登记的客户端返回 `404`，请求体超过 2048 字节返回 `413`，同一 App 服务实例内每产品每租户每分钟最多 120 次，超限返回 `429`。
- `provider`、`platform`、`sdkVersion`、`appId`、`placementId`、`format`、`stage`、`reason`、`elapsedMs` 必填。新客户端还发送 `slotId`。`elapsedMs` 从初始化起算。仅 `Sdk` 和 `NoFill` 带短字符串 `errorCode`，缺失或不符合格式的厂商码记为 `unknown`。`Timeout`、`EmptyMaterial` 和 `EmptyView` 不填厂商码。不会上传原始消息、交易号、账号、设备标识或 Logcat。

在 App 宿主日志里搜 `AppAdError Product=wjys`，按 `PlacementId=`、`Stage=`、`Reason=`、`ErrorCode=` 和时间过滤。已配置 OTLP 日志出口和 Loki 采集时，在 Grafana Explore 选择实际 App 日志流，追加 `|= "AppAdError Product=wjys" |= "ErrorCode=9902"`。超时用 `|= "Reason=Timeout"`。`204` 不能证明 Loki 已采集，需另查采集链路。后台「广告日志」只归档唯一匹配当前有效广告位的失败记录，应用编号取 CMS 广告位的内部应用 ID。未匹配时仅保留技术日志。

## 联调与上线边界

- 逐一试播五个入口，检查加载期间取消、超时、失败重试和回到首页。出现 `9902` 时查看菜单提示。只有厂商消息明确包含「无广告返回」时才标注无填充。按测试包名、应用 ID、广告位 ID 和测试时间在广告平台查看各广告源的返回原因。
- 有填充后，在横屏真机上复核开屏关闭、插屏播放、信息流渲染与移除、Banner 高度、遥控器焦点、激励完整播放与中途退出。仅在可控测试设备上操作，不点击广告或执行下载安装。
- 首期采用手动联调菜单。正式投放前需确认业务触发点、展示频率、正式位和 SDK 隐私披露，复核第三方 AAR 自动注册的 Provider、权限与启动行为。验证会员奖励时核对领取前后的会员有效期，重复回调不得再次延期。真实填充、厂商回调与实机到账需单独验收。

## 厂商文档

[服务端验奖](https://doc.apexadx.com/server/reward-callback) · [Flutter 集成](https://doc.apexadx.com/flutter/integration) · [Android 集成](https://doc.apexadx.com/android/integration) · [初始化](https://doc.apexadx.com/android/init) · [激励视频](https://doc.apexadx.com/android/reward) · [开屏](https://doc.apexadx.com/android/splash) · [插屏](https://doc.apexadx.com/android/interstitial) · [信息流](https://doc.apexadx.com/android/native) · [Banner](https://doc.apexadx.com/android/banner)
