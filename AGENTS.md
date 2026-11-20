# MarcoMovie 二次开发分支约定

用户于 2026-11-20 确定以下规则，适用于本仓库后续工作。

- `main`：上游同步分支，跟踪 GitHub `origin/main`，用于获取 MarcoMovie 更新；不直接提交玩界二次开发改动。
- `wj`：长期二次开发分支，承载玩界功能、接口迁移及项目配置，并通过合并 `main` 接收上游更新。
- 日常开发默认使用 `wj`；其他临时功能分支应从 `wj` 创建，完成后合入 `wj`。
- 打包、验收和上线均以 `wj` 的确定提交为依据，发布标签指向该提交，并记录对应 commit；不能用 `main` 的构建替代玩界发布包。
- 保留上游历史：`main` 使用快进更新；在 `wj` 合并 `main` 并解决冲突，不把二开分支重置为上游版本。

## 获取与接收上游更新

先确认工作区改动已妥善保存，再在仓库根目录执行：

```powershell
git fetch origin
git switch main
git merge --ff-only origin/main
git switch wj
git merge main
```

合并后运行与改动有关的各端检查，再从 `wj` 打包验收。

当前 `origin` 指向原作者仓库 `https://github.com/Pilipala9919/MarcoMovie.git`；本次仅建立本地分支，尚未配置自有二开远端或推送 `wj`。上游附带的 CI/发布工作流不代表已经部署了玩界发布渠道，接入自有远端时需使正式发布入口符合上述 `wj` 规则。

## 产品显示名称

- `wj` 的软件显示名、窗口标题和界面品牌文字统一为 **玩界影视**；Lite 发行版保留 `Lite` 后缀。
- 平台重建时通过 `flutter/prepare_platform.py`、`tvos/prepare_tvos.py` 和各原生平台资源保留名称；Windows 安装器使用 `scripts/windows_installer.iss`。
- 改显示名不改包标识、签名、存储目录、备份协议、上游更新资源标识或原作者版权信息，避免影响已有数据与安装升级。
