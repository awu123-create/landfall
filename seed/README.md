# Seed：Sprint-1 确定性演示数据

本目录是工作包 8 的交付物之一：一套**可重复重置**的演示种子，保证「断网 + 重启容器 + 一键灌入」后
用户端、个人主页与后台统计看板都有真实数据可看。

种子只包含演示账号、关注关系、标签、作品与媒体素材，不写入任何业务代码，也不修改既有 Flyway 迁移。

## 文件

| 文件 | 作用 |
| :--- | :--- |
| `generate-images.py` | 离线生成 14 张固定尺寸/固定配色的演示封面图（Pillow + 系统中文字体），可重复执行 |
| `images/post-01.jpg` ~ `post-14.jpg` | 生成的封面图，已提交入库，演示机无需安装 Pillow |
| `00_reset.sql` | 按固定 UUID 前缀删除旧种子行，可反复执行 |
| `01_accounts.sql` | 3 个演示账号、`ROLE_USER` 绑定、互关关系（V002）、活跃行为流水 |
| `02_posts.sql` | 8 个标签、18 条作品、24 条作品-标签关联；列对齐 V003（`post_type`；V003 的计数列由 `DEFAULT 0` 填充，不显式写入） |
| `03_media.sql` | 14 条 `media_assets`，图片由 `GET /api/v1/public/media/{assetId}/raw` 读取 |

一键入口：[`scripts/seed.sh`](../scripts/seed.sh)（Git Bash / WSL / Linux / macOS）与
[`scripts/seed.ps1`](../scripts/seed.ps1)（Windows PowerShell，语义一致）。

## 演示账号

三个账号使用同一个本地演示口令，口令哈希在 `01_accounts.sql` 中固化为 BCrypt 字面量，
因此灌种子时不需要执行任何 Java 代码。**仅供本地演示，禁止用于任何真实环境。**

| 用户名 | 昵称 | UUID | 说明 |
| :--- | :--- | :--- | :--- |
| `seed_yufeng` | 屿风 | `019ac1a0-5e00-7a00-8a00-000000000101` | 与 `seed_haiyan` 互关；有 1 条仅好友可见作品、1 条仅自己可见作品 |
| `seed_haiyan` | 海盐 | `019ac1a0-5e00-7a00-8a00-000000000102` | 与 `seed_yufeng` 互关，用于演示「互相关注」 |
| `seed_linjian` | 林间 | `019ac1a0-5e00-7a00-8a00-000000000103` | 被 `seed_yufeng` 单向关注，用于演示「已关注 / 回关」 |

登录口令：`Seed@12345` <!-- pragma: allowlist secret -->

超级管理员仍由后端 `landfall.auth.bootstrap-admin.*` 在首次启动时初始化（默认 `admin` / `Admin123456`，
见根目录 `.env.example`），本种子不创建、不覆盖管理账号。

## UUID 号段分配

所有种子行共享前缀 `019ac1a0-5e00-7a00-8a00-`，`00_reset.sql` 只按该前缀删除，互不误伤：

| 号段 | 实体 |
| :--- | :--- |
| `...0000000001xx` | `sys_user`（3 个账号） |
| `...0000000002xx` | `sys_user_role` |
| `...0000000003xx` | `user_follows` |
| `...0000000004xx` | `tags` |
| `...0000000005xx` | `post_tags` |
| `...0000000006xx` | `media_assets`（14 条） |
| `...0000000007xx` | `posts`（18 条） |
| `...0000000008xx` | `user_activity_logs` |

## 作品清单

共 18 条：14 条图文（`post_type='IMAGE'`）+ 4 条纯文本（`'TEXT'`），其中 1 条 `FRIENDS`、1 条 `PRIVATE`，
其余 `PUBLIC`；时间偏移固定，保证演示当天「最新排序」与「近 7 日趋势」都有内容。

| # | 作者 | 形态 | 可见性 | 标签 | 媒体资产 / 图片 |
| :--- | :--- | :--- | :--- | :--- | :--- |
| 01 | 屿风 | IMAGE | PUBLIC | 旅行 / 摄影 | `...0601` / `post-01.jpg` |
| 02 | 屿风 | IMAGE | PUBLIC | 咖啡 / 手冲 | `...0602` / `post-02.jpg` |
| 03 | 屿风 | IMAGE | PUBLIC | 城市漫游 / 摄影 | `...0603` / `post-03.jpg` |
| 04 | 屿风 | TEXT | PUBLIC | 读书 | — |
| 05 | 屿风 | IMAGE | PUBLIC | 读书 / 设计 | `...0604` / `post-04.jpg` |
| 06 | 屿风 | IMAGE | PUBLIC | 周末计划 | `...0605` / `post-05.jpg` |
| 07 | 屿风 | IMAGE | PUBLIC | 摄影 | `...0606` / `post-06.jpg` |
| 08 | 屿风 | IMAGE | PUBLIC | 咖啡 | `...0607` / `post-07.jpg` |
| 09 | 屿风 | IMAGE | PUBLIC | 设计 | `...0608` / `post-08.jpg` |
| 10 | 海盐 | IMAGE | PUBLIC | 旅行 / 城市漫游 | `...0609` / `post-09.jpg` |
| 11 | 海盐 | IMAGE | PUBLIC | 周末计划 | `...060a` / `post-10.jpg` |
| 12 | 海盐 | IMAGE | PUBLIC | 读书 | `...060b` / `post-11.jpg` |
| 13 | 海盐 | TEXT | PUBLIC | 旅行 | — |
| 14 | 海盐 | IMAGE | PUBLIC | 摄影 | `...060c` / `post-12.jpg` |
| 15 | 海盐 | TEXT | PUBLIC | 周末计划 | — |
| 16 | 林间 | IMAGE | PUBLIC | 旅行 | `...060d` / `post-13.jpg` |
| 17 | 屿风 | IMAGE | FRIENDS | 旅行 / 周末计划 | `...060e` / `post-14.jpg` |
| 18 | 林间 | TEXT | PRIVATE | 旅行 | — |

## 运行

```bash
# 1) 起数据库（或使用已有 PostgreSQL 16）
docker compose up -d --wait

# 2) 让后端至少启动一次以执行 V001/V002（V003 未合入时步骤 2/3 会显式报错）
make backend-run

# 3) 一键重置并灌入
scripts/seed.sh

# Windows 无 Git Bash 时
pwsh -File scripts/seed.ps1
```

常用参数：

| 参数（sh / ps1） | 作用 |
| :--- | :--- |
| `--no-reset` / `-NoReset` | 只补插，不清理旧种子 |
| `--storage-dir <目录>` / `-StorageDir` | 图片落位目录，默认 `backend/uploads/images` |
| `--via-docker` / `-ViaDocker` | 通过 `docker compose exec postgres psql` 执行，无需本机 psql |
| `--dry-run` / `-DryRun` | 只检查依赖与文件，不连库 |
| `--psql <路径>` / `-PsqlPath` | 指定 psql 可执行文件 |

> Windows 上若提示 `running scripts is disabled`，用
> `powershell -ExecutionPolicy Bypass -File scripts\seed.ps1` 运行；
> `-ViaDocker` 会把 SQL 经 stdin 送进容器（`psql -f -`），不需要把仓库目录挂载进容器。

## 一条命令拉起演示环境（Windows）

[`scripts/demo-up.ps1`](../scripts/demo-up.ps1) 按固定顺序一键完成：`docker compose up -d --wait` → 启动后端（等健康检查）→ 灌种子 → 启动前端（`--host`，局域网可访问）。
已运行的服务会自动复用，失败会停在对应阶段并打印日志路径。

```powershell
# 启动（首次建议加 -ExecutionPolicy Bypass）
powershell -ExecutionPolicy Bypass -File scripts\demo-up.ps1

# 只重启后端与前端、不重灌种子
powershell -ExecutionPolicy Bypass -File scripts\demo-up.ps1 -SkipSeed

# 停止（数据卷保留；种子需重新灌入时再运行 seed.ps1）
powershell -ExecutionPolicy Bypass -File scripts\demo-up.ps1 -Stop
```

前提：Docker 镜像已缓存、已安装 JDK 21（脚本会自动探测 IntelliJ JBR）、已安装 Node ≥ 22 与 pnpm 且执行过 `pnpm --dir frontend install`。
断网可运行；首次启动后端的 Maven 依赖需已下载到本机 `~/.m2`。

## 图片落位与读取方式

`03_media.sql` 中 `media_assets.raw_url` 写的是存储根目录下的相对路径（`/images/post-XX.jpg`），
`scripts/seed.sh` 会把 `seed/images/*.jpg` 复制到：

```text
backend/uploads/images/          # 默认落位
```

对应后端配置 `landfall.storage.local-path`（缺省 `./uploads`；由 `make backend-run` 在 `backend/` 目录启动，
因此实际根目录是 `backend/uploads/`）。浏览器通过：

```text
GET /api/v1/public/media/{assetId}/raw
```

读取图片字节流（`MediaFileService` 会校验 `media_assets` 行、`media_type='IMAGE'` 与路径穿越）。
`media_assets.metadata` 里的 `width` / `height` 供瀑布流计算卡片比例。

如需换落位目录，用 `--storage-dir` 指定，并同步设置 `landfall.storage.local-path`。

## 依赖与失败语义

| 依赖 | 未满足时的行为 |
| :--- | :--- |
| `V001__auth_init_rbac.sql` | `01_accounts.sql` 直接报错（表不存在），属于必须前置 |
| `V002__social_init_follows.sql` | 已合入 `dev`；缺失时 `01_accounts.sql` 的 `user_follows` 插入报错 |
| `V003__post_init_tables.sql`（PR #44） | `02_posts.sql` / `03_media.sql` 抛异常中止并列出缺失表/列，绝不静默跳过 |

失败即大声报错（见根目录 `CODING_STANDARDS.md` 的「显式失败」一节），不写兜底假数据。

## 校验口径

脚本结束前会用固定前缀统计：

- `sys_user` = 3、`user_follows` = 3；
- `posts` = 18、`tags` = 8、`post_tags` = 24、`media_assets` = 14（作品表存在时）。

任一项不符时退出码为 `3`，便于 CI/门禁直接判定。
