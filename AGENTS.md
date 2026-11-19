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
