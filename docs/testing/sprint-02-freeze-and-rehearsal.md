# Sprint-2 功能冻结与课堂彩排手册

> 适用：Sprint-2（12.07–12.11），配合 [`acceptance-checklist.md`](./acceptance-checklist.md) 使用。
> 目标：冻结前把「能演示/不能演示」钉死，彩排时只按清单走，不临时改代码。

## 1. 时间线

| 时间 | 动作 |
| :--- | :--- |
| 12.10 中午前 | 包 8 种子 v2 灌库；`smoke --profile core` 零 FAIL / 零 SKIP |
| 12.10 下午 | 各包按验收清单自查；阻断项记缺陷并同步负责人 |
| 12.10 18:00 | **功能冻结**：之后只修阻断演示的缺陷，提交加 `[freeze]` 前缀 |
| 12.11 上午 | 断网彩排两遍：桌面 1280 + 窄屏 390；8 人各自展示路径 |
| 12.11 下午 | 课堂迭代报告 |

## 2. 冻结前门禁

### 2.1 环境

```powershell
cd D:\dsh\software\landfall
docker compose up -d --wait
# 启动后端（JDK 21）与前端
powershell -ExecutionPolicy Bypass -File scripts\demo-up.ps1
```

### 2.2 种子与冒烟

```powershell
# 重置并灌入（可重复）
powershell -ExecutionPolicy Bypass -File scripts\seed.ps1 -ViaDocker

# core：已合入接口，目标零 SKIP（当前基线 PASS=55）
python tests\smoke\smoke.py --profile core --json smoke-core.json --markdown smoke-core.md

# full：依赖全部合入后，目标零 SKIP（当前基线 PASS=55，视频 Range 已启用）
python tests\smoke\smoke.py --profile full --strict --markdown smoke-full.md
```

### 2.3 仓库门禁

```bash
python scripts/check-docs.py
python scripts/check-migrations.py
make backend-verify
make backend-it
make frontend-verify
make check-contract
```

Windows 无 GNU make 时按 `docs/agents/github.md` 的等价命令执行；以 CI 为准。

## 3. 冻结规则

- 停止新增功能、重构、依赖升级；
- 只修「阻断演示」的缺陷：首页打不开、登录失败、种子灌不进、关键页面白屏；
- 修复分支命名 `fix/[freeze]-<slug>`，PR 标题加 `[freeze]`；
- 每修一处，复跑 `smoke --profile core` + 对应验收项；
- 缺陷分级：**阻断**（现场无法演示）/ **严重**（主链路可用但明显错误）/ **一般**（文案、样式）；
- 阻断项未清零不进入彩排。

## 4. 8 人展示路径与降级

| 包 | 展示路径 | 依赖/降级 |
| :--- | :--- | :--- |
| 1 | 登录/注册、改密后旧会话失效、后台用户管理接口 | 后台页面待包 6 时只演示接口 |
| 2 | 九宫格上传 3 图 → 发布；单视频发布 → 拖动进度条看 206；编辑换图/删除 | V005 已合入；若上传异常用种子多图作品详情兜底 |
| 3 | 首页排序、搜索筛选、详情页 | 封面 404 时用占位/直链接口说明 |
| 4 | 点赞收藏、评分、评论 | PR 未合入则说明依赖并展示接口 |
| 5 | 关注流、主页、资料编辑 | 已合入，可全链路 |
| 6 | 管理员登录、用户/RBAC/作品管理 | 登录页未合入则直链 + 说明 |
| 7 | 敏感词热更新、看板二期、推荐排序 | 已合入 |
| 8 | 种子 v2 重置、冒烟报告、验收清单 | 本手册 |

## 5. 断网彩排步骤

1. 提前缓存：Docker 镜像、Maven 依赖、`frontend/node_modules`、种子图片/视频；
2. 断开网络（或禁用网卡），保留本机回环；
3. `docker compose up -d --wait` → 启动后端 → `seed.ps1 -ViaDocker`；
4. 打开首页/详情/主页/管理端，按验收清单逐项勾；
5. 运行 `smoke --profile core`，留存 JSON/Markdown；
6. 打开种子多图作品，确认 `post-15/16/17` 顺序；打开短视频拖动进度条，确认 206；
7. 记录失败项、截图、traceId，彩排后只修阻断项。

## 6. 降级预案

| 故障 | 处理 |
| :--- | :--- |
| 后端起不来 | 检查 8080 占用、Flyway 版本、`backend.log`；回退到上一提交 |
| 种子失败 | `seed.ps1 -DryRun` 检查文件；确认 V001–V005；必要时只灌 01–03 |
| 首页封面裂图 | 说明 `coverUrl` 契约问题，展示媒体接口直链 |
| 视频不能播 | 检查文件是否在 `backend/uploads/videos`，确认 Range 请求返回 206 |
| 管理端无登录页 | 直链 `/dashboard`，说明包 6 待合入 |
| 网络不可用 | 用本机 `localhost`，不要依赖公网图片 |

## 7. 证据留存

- `smoke-core.json` / `smoke-core.md`（冻结前）；
- `smoke-full.md`（依赖合入后）；
- 验收清单第 11 节执行记录；
- 彩排录屏/截图（桌面 + 窄屏各一套）；
- 缺陷登记与修复 PR 链接。

## 8. 冻结记录

| 时间 | 冻结结论 | 阻断项 | 负责人 | 复跑结果 |
| :--- | :--- | :--- | :--- | :--- |
|  |  |  |  |  |
