# 仓库更新汇报 · 2026-11-19

已将 main 从 82cffdd703b9d70bdfb86a17f877bdbdb00b3024 快进更新至 5063b8e92651de63f3b8ef12547865b89e7b2912，与本次取得的 origin/main 一致。最新提交时间：2026-11-19 21:22:41 +0800。

本次累计 193 个提交、917 个文件变化，新增 234681 行、删除 23245 行；其中包含 Flutter 源码目录迁移，行数不等同全部新增功能。

## 当前各端版本

| 客户端 | 最新版本 |
|---|---|
| Android TV / 盒子 | 0.5.26（code 90） |
| Android 手机 / 平板 | 0.5.26（code 89） |
| Android Lite | 0.5.7 |
| Windows | 0.5.24 |
| macOS | 0.5.19 |
| iOS / iPadOS | 0.5.33 |
| Apple TV（新增） | 0.1.1，tvOS 16+ |
| HarmonyOS NEXT（新增） | 0.1.1，API 12+ |

版本依据：android/edition-versions.json、flutter/edition-versions.json；以下功能归纳依据本次提交范围与上游 CHANGELOG / docs/releases，不表示已在本机重新验收。

## 主要变化

1. 新增两个系统客户端：tvos/ 内的原生 SwiftUI / AVKit Apple TV 客户端；flutter/ohos/ 内的 HarmonyOS NEXT 通用客户端，覆盖手机、平板/2in1、智慧屏。新增沉浸详情、分页选集、客厅柔光主题，以及不依赖外部 Node 的 QuickJS DRPY / Guard / CatPaw 运行时。
2. Android TV 大幅改版：V17 界面、海报墙、导航与大字焦点、拼音首字母片名联想、搜索分页、暂停标记、续播字幕、历史进度；新增扫码搜索输入、DLNA/网页投屏接收、HDR10/HEVC相关处理及伪装媒体识别。
3. Windows 桌面界面和播放升级：柔光渐变/图片背景、顶部导航、底部悬浮播放控制栏；改进4K缓存/硬解、起播超时与切线降档、鼠标唤醒防抖，修复中文输入法组合态回车误搜。
4. 手机与Apple端体验改进：Android设置与弹窗、并发搜索和云盘交互优化；iPad/iPhone全屏隐藏系统栏、首页快照缓存、搜索异常日志限制与封面匹配修复；macOS本地订阅/ZIP文件导入权限修复。
5. 网盘与片源扩展：夸克/UC/百度/阿里扫码和跳转授权、4K原画与6路Range分片回环代理、失效分享诊断与同站备用版本回捞；增加WEX/FTY/WoGG/JumiTV等适配及DoH/引擎自愈改进。平台兼容不同，不能据此认定所有来源和私人账号均可用。
6. 订阅管理与同步：线路分组、单条编辑、批量删除与恢复；WebDAV/局域网同步v2、只同步订阅开关、JSON备份文件导入导出及并发/原子写盘加固。
7. Lite能力补齐：直播、XML CMS、本地媒体代理、扫码搜索、投屏、分组编删、老系统TLS/根证书兼容、单采集站API直接导入。
8. 安全与工程变化：系统凭据安全存储、隐私PIN强化、脱敏诊断日志、海报缓存/播放器订阅释放及CI/测试扩展；Flutter正式源码从src迁至lib，构建与版本同步脚本同步调整。

## 本地文件处理和核查

- 已跟踪文件没有本地修改，执行 git merge --ff-only origin/main 成功，无合并提交；HEAD 与 origin/main 无分叉，已跟踪与暂存内容一致。
- 原有194个未跟踪文件均已按SHA256核对保留或备份。
- 本地旧 flutter/lib 是上次构建生成目录，与上游新的正式源码目录重名；已将整个旧目录移至下方备份，再检出新版正式源码，避免旧生成文件混入新版lib。
- 备份目录：D:\Users\develop\WanJieTV\MarcoMovie-update-backup-20261119-4ae8d06f
- 备份中保留 flutter/lib、原文件SHA256清单 local-files-before.json、原提交 previous-head.txt、更新日志 merge.log。
- RUN-ALL-CLIENTS-PROMPT.md、RUN-STATUS.md、Start-Clients.ps1 与旧构建产物保留。它们属于上次0.5.6/0.5.2时代的运行资料，未代表本次版本；尤其旧提示词中src为源码的描述已经过时，应以新版flutter/README.md的lib为准。旧启动脚本仍指向旧安装包和旧Release目录。

## 验证范围

本次只更新仓库、检查Git一致性和原文件保全，没有重新构建、安装、运行新版客户端，没有下载或替换dist中的旧安装包。上游说明中的测试、发布与真机边界属于其记录，不冒充本次本机验证。后续构建应按新版docs/BUILD.md、flutter/README.md、tvos/README.md及鸿蒙构建说明执行。

完整版本明细：CHANGELOG.md；各端版本说明：docs/releases/。
