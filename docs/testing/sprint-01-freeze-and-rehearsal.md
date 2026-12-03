# Sprint-1 周四冻结与周五离线彩排手册

> 对应团队 Sprint-1 迭代方案的周四/周五节点，按当前 `dev`（2026-12-03）实际代码树维护。
> 本手册由工作包 8 主持执行，目的是把「能不能演示」变成一组可复现的命令和一张可勾选的清单，
> 冻结之后只修阻断演示的缺陷，不再合并新功能。

## 1. 时间线（以 2026-12-03 / 12-04 为准）

| 时间 | 动作 | 负责人 | 产出 |
| :--- | :--- | :--- | :--- |
| 周三 18:00（已过） | 弹性项裁定：点赞收藏（#40）、组合搜索（#25） | 包 8 主持、全员确认 | 见第 2 节结论 |
| 周四 12:00（已过） | 灌入确定性种子并跑通全量门禁 | 包 8 | 门禁输出 + 冒烟报告 |
| **周四 18:00** | **功能冻结**：`dev` 只接受阻断演示的修复 | 全员 | 冻结记录 |
| 周五 09:00 | 断网环境下按 1280px / 390px 完整彩排第一轮 | 包 8 + 各包 | 缺陷清单 |
| 周五 13:30 | 第二轮彩排 + 兜底录屏 | 包 8 | 彩排通过记录 |
| 周五 下午 | 正式迭代展示 | 全员 | — |

## 2. 弹性项裁定（结论）

| 弹性项 | Issue / PR | 现状 | 裁定 |
| :--- | :--- | :--- | :--- |
| 作品点赞与收藏 | #18 / PR #40 | 未合入 `dev`（依赖 V003） | **顺延第二周** |
| 多维组合搜索 | #25 | 未启动 | **顺延第二周** |

裁定原则不变：主线（首页、注册登录、详情、个人主页关注、后台看板）任一链路未通，一律不纳入弹性项。

## 3. 周四门禁清单

### 3.1 环境

```bash
docker compose up -d --wait      # 本机没有 GNU make 时直接用这条
make up                          # 等价写法
```

确认 `postgres`、`redis` 两个容器均为 `healthy`。

### 3.2 门禁命令

| 门禁 | 命令 | 通过标准 |
| :--- | :--- | :--- |
| 文档链接与指针 | `make check-docs` | `docs check ok` |
| Flyway 命名与历史不可改 | `make check-migrations` | `migration check ok` |
| 后端免容器全量 | `make backend-verify` | BUILD SUCCESS，Spotless/Checkstyle 无报错 |
| 后端真库集成 | `make backend-it`（需先 `make up`） | 全部 `*IT` 通过 |
| 前端全量 | `make frontend-verify` | oxfmt / oxlint / vue-tsc / vitest / vite build 全绿 |
| 契约零漂移 | `make check-contract` | `git diff --exit-code` 为空 |
| 一键汇总 | `make check` | 上述免容器项全部通过 |

Windows 无 GNU make 时的等价命令：

```powershell
cd backend; .\mvnw.cmd -B verify
cd backend; .\mvnw.cmd -B test-compile failsafe:integration-test failsafe:verify
pnpm --dir frontend verify
python scripts/check-docs.py
python scripts/check-migrations.py
```

> **Windows 注意**：`pnpm format:check` 在本机 `core.autocrlf=true` 时会把全仓文件判成未格式化（#45 已记录），
> 该结果不作为本地门禁依据，以 CI（Linux）为准。

### 3.3 种子与冒烟

```bash
# 1) 重置并灌入演示数据（幂等，可重复执行；V003 未合入时 02/03 显式报错）
scripts/seed.sh --reset
# Windows：pwsh -File scripts/seed.ps1

# 2) 接口冒烟（记录证据）
python tests/smoke/smoke.py --json docs/testing/artifacts/smoke-$(date +%Y%m%d-%H%M).json
```

通过标准：

- `scripts/seed.sh` 退出码 0；V003 合入后计数 `账号=3 关注=3 作品=18 标签=8 关联=24 媒体=14`；
- 冒烟无 FAIL；SKIP 项必须在 Issue 中有对应说明，且**不能出现在本周演示链路上**；
- 本周演示链路（登录注册、首页、详情、个人主页、后台看板）对应的冒烟用例应为 PASS 或人工验收通过。

> `docs/testing/artifacts/` 下的报告属于现场证据，默认本地保留，不入库。

## 4. 周四 18:00 功能冻结

冻结后允许合入的改动只有两类：

1. **阻断演示**的缺陷修复（演示链路走不通、页面白屏、数据明显错误）；
2. 只改文案、配置或文档、且不改变对外行为的修复。

冻结后禁止：新功能、重构、依赖升级、数据库迁移、接口契约变更、样式大改。
每一条冻结期修复都要在 PR 标题加 `[freeze]`，并由包 8 复跑第 3 节门禁后合入。

## 5. 缺陷分级与放行

| 级别 | 定义 | 冻结期处理 |
| :--- | :--- | :--- |
| 阻断 | 演示链路任一步无法完成（首页空白、登录失败、详情 500、看板白屏） | 必须修，修完复跑门禁 |
| 严重 | 主流程可走通但结果错误（计数不对、排序错乱、403 页缺失、图片不显示） | 优先修；来不及则现场避开该步骤并在演示脚本标注 |
| 一般 | 样式、文案、空态等不影响主流程 | 冻结期不修，记 Issue 顺延 |

## 6. 本周可演示 / 不可演示（以 `dev` 为准）

| 链路 | 状态 | 说明 |
| :--- | :--- | :--- |
| 注册 / 登录 / 退出 / 会话恢复 | 可演示 | 真实接口（auth） |
| 发现首页（4 列 / 2 列、三形态卡片、三态） | 可演示（**图片依赖公网**） | 数据来自 `features/feed/mock-posts.ts` |
| 作品详情（单栏、三态、互动挂载点） | 可演示（mock） | `/posts/:postId` |
| 个人主页 / 粉丝 / 关注列表 | 可演示 | 真实 social 接口 + 种子数据 |
| 关注 / 取关 | 可演示 | `POST/DELETE /api/v1/users/{id}/follow` |
| 后台 `/dashboard` | 部分可演示 | 看板已落盘；**无登录页与路由守卫**（包 6） |
| 发布作品 | 不可演示 | `/publish` 与 `POST /api/v1/posts`（PR #44）未合入 |
| 点赞 / 收藏 / 评论 / 评分 | 不可演示 | PR #40 未合入 |
| 检索 | 不可演示 | #25 未启动 |

## 7. 周五离线彩排

### 7.1 准备（09:00 前）

- 预拉镜像、预装前端依赖、预构建前端产物（`pnpm --dir frontend build`）；
- 录屏兜底：预录一份完整演示，存本地；
- 两套视口：1280px 桌面、390px 窄屏（DevTools 设备模拟）；
- 备选热点：首页/详情为 mock + picsum，**断网无图**，必要时用手机热点只保证图片可加载。

### 7.2 断网步骤

1. 关闭 Wi-Fi / 拔网线，确认 `ping github.com` 失败；
2. `docker compose down && docker compose up -d --wait`；
3. `scripts/seed.sh`；
4. 按 [`acceptance-checklist.md`](./acceptance-checklist.md) 第 1～8 节完整走一遍，记录时间与结果；
5. 第二轮重复步骤 2～4，确认结果可复现。

### 7.3 降级预案

| 故障 | 现场处理 |
| :--- | :--- |
| 首页/详情断网无图 | 说明是 mock 数据源限制（Issue #54），改用可联网热点，或按文字结构讲解；不现场改代码 |
| 发帖链路不可用 | 不在演示脚本里承诺发布；如被问到，说明 PR #44 进度 |
| 后台统计接口失败 | 展示预留的统计截图，说明接口已联调（附冒烟报告） |
| 媒体图片 404（V003 合入后） | 检查 `backend/uploads/images` 是否已由 seed 脚本复制，或重跑 `scripts/seed.sh --storage-dir <目录>` |
| 后端起不来 | 播放预录视频完成演示，现场只展示代码与文档 |

## 8. 证据留存

| 证据 | 存放位置 | 留存人 |
| :--- | :--- | :--- |
| 门禁命令输出 | 本地日志 / PR 正文 Evidence 段 | 包 8 |
| 冒烟 JSON 报告 | `docs/testing/artifacts/`（本地） | 包 8 |
| 验收清单执行记录 | [`acceptance-checklist.md`](./acceptance-checklist.md) 第 9 节 | 包 8 |
| 彩排录屏 | 本地视频文件 | 包 8 |

## 9. 冻结记录

| 时间 | 动作 | 执行人 | 结论 |
| :--- | :--- | :--- | :--- |
| 2026-12-02 18:00 | 弹性项裁定（点赞收藏、搜索顺延） | 包 8 | 顺延第二周 |
|  | 周四种子 + 门禁 |  |  |
|  | 冻结 |  |  |
|  | 周五第一轮彩排 |  |  |
|  | 周五第二轮彩排 |  |  |
