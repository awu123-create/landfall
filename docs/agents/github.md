# Pull Requests 与分支协作（GitHub）

本仓库采用 **`dev` 日常集成主干 + `main` 里程碑发布分支** 模式：日常开发切片在独立分支与独立 worktree（`../landfall-worktrees/<slug>`）推进，通过 Pull Request Squash merge 合入 `dev`；自动化或 Agent 调用 `gh` CLI 时前置 `GH_PROMPT_DISABLED=1`。

## 目标分支与创建 PR

```bash
GH_PROMPT_DISABLED=1 gh pr create --base dev --title "..." --body "..."
```

- 禁止直接向 `dev` 或 `main` 推送提交；PR 标题遵循 Conventional Commits，正文按 `.github/pull_request_template.md` 填写。
- 合入 `dev` 默认采用 **Squash merge**，合入后清理远端源分支、本地分支与对应 `../landfall-worktrees/<slug>` 目录。

## 源分支更新与重开规则

先通过 `git status -sb` 与 `GH_PROMPT_DISABLED=1 gh pr list --head "<source>" --state all` 确认源分支状态：

- **存在 `OPEN` PR**：在原分支继续提交并 `git push`；`rebase` 后仅允许 `git push --force-with-lease`（禁止裸 `--force`）。
- **尚无远端分支**：首次推送使用 `git push -u origin HEAD`。
- **仅存在 `MERGED` 或 `CLOSED` PR**：禁止复用已关闭分支，从最新 `origin/dev` 切出新 `<type>/<id>-<slug>` 分支。

## 合入前校验清单

1. **静态、测试与契约零漂移**：运行 `make check`（串联 `backend-verify`、`check-contract`、`frontend-verify`）全绿；遇 `frontend/packages/shared/src/api/generated/` 冲突不手解，重跑 `make openapi-export && make frontend-api` 覆盖。
2. **迁移不可变与真容器验证**：禁止修改任何已合入 `dev` 的历史 `V*.sql` 迁移；涉及后端、SQL、对象存储或容器编排改动时，运行 `make backend-it` 及全栈 `make verify`（`up` + `seed` + `smoke`）通过。
3. **工作区卫生与单向门确认**：`git status` 干净无遗留临时文件或密钥；涉及表结构迁移、配置/密钥、破坏性删除等单向门改动时，在 PR 正文写明影响范围与回滚方案并经人工确认后再合入。
