# Seed：Sprint-2 确定性演示数据

本目录是工作包 8 的交付物之一：一套**可重复重置**的演示种子，保证「断网 + 重启容器 + 一键灌入」后
用户端、个人主页、敏感词治理与后台统计都有真实数据可看。

种子只写入演示账号、关注关系、标签、作品、媒体与敏感词样本，不修改业务代码，也不修改既有 Flyway 迁移。
评分/评论/赞藏样本等包 4 的表合入后再补，避免依赖未定稿的表结构。

## 文件

| 文件 | 作用 |
| :--- | :--- |
| `generate-images.py` | 离线生成 18 张固定尺寸/配色的演示图（含 3 张多图素材与 1 张视频封面），可重复执行 |
| `generate-video.py` | 用 Pillow 绘制动态日落/海浪/飞鸟，再由 ffmpeg 编码成 4 秒 1280×720 的 `demo-01.mp4`（已提交，演示机无需 ffmpeg） |
| `images/post-01.jpg` ~ `post-18.jpg` | 已提交入库的演示图，演示机无需安装 Pillow |
| `videos/demo-01.mp4` | 已提交入库的 4 秒动态样片（日落、海浪、飞鸟，无文字水印，封面 `post-18.jpg`） |
| `00_reset.sql` | 按固定 UUID 前缀清理旧种子；缺表只 NOTICE，不阻断 |
| `01_accounts.sql` | 5 个演示账号、角色绑定、互关关系、活跃流水 |
| `02_posts.sql` | 10 个标签、20 条作品（含多图/短视频）、28 条作品-标签关联 |
| `03_media.sql` | 18 条 `media_assets`（14 张原图 + 3 张多图 + 1 个视频），多图写入 V005 `sort_order` |
| `05_moderation.sql` | 3 条敏感词样本（1 条 HIGH + 2 条 NORMAL） |

一键入口：[`scripts/seed.sh`](../scripts/seed.sh)（Git Bash / WSL / Linux / macOS）与
[`scripts/seed.ps1`](../scripts/seed.ps1)（Windows PowerShell，语义一致）。

## 演示账号

所有账号使用同一本地演示口令，口令哈希在 `01_accounts.sql` 中固化为 BCrypt 字面量。
**仅供本地演示，禁止用于任何真实环境。**

| 用户名 | 昵称 | UUID | 说明 |
| :--- | :--- | :--- | :--- |
| `seed_yufeng` | 屿风 | `...0101` | 与 `seed_haiyan` 互关；有 FRIENDS / PRIVATE 作品 |
| `seed_haiyan` | 海盐 | `...0102` | 与 `seed_yufeng` 互关；短视频作者 |
| `seed_linjian` | 林间 | `...0103` | 被 `seed_yufeng` 单向关注 |
| `seed_moderator` | 审核员 | `...0104` | 绑定 `ROLE_MODERATOR`，用于敏感词/复审边界 |
| `seed_smoke` | 冒烟测试 | `...0105` | 仅自动化冒烟使用，封禁/改密等破坏性用例只碰它 |

登录口令：`Seed@12345` <!-- pragma: allowlist secret -->

超级管理员仍由后端 bootstrap 初始化（默认 `admin` / `Admin123456`，见根目录 `.env.example`），
种子不创建、不覆盖管理账号。

## UUID 号段

所有种子行共享前缀 `019ac1a0-5e00-7a00-8a00-`，`00_reset.sql` 只按该前缀清理：

| 号段 | 实体 |
| :--- | :--- |
| `...01xx` | `sys_user`（5 个账号） |
| `...02xx` | `sys_user_role` |
| `...03xx` | `user_follows` |
| `...04xx` | `tags`（10 个） |
| `...05xx` | `post_tags`（28 条） |
| `...06xx` | `media_assets`（18 条） |
| `...07xx` | `posts`（20 条） |
| `...08xx` | `user_activity_logs` |
| `...09xx`–`...0bxx` | 预留给后续 `post_likes`/`post_collects`/`post_ratings`/`comments`（表合入后启用） |
| `...0cxx` | `sensitive_words` |

## 作品与媒体

共 20 条：15 条图文（含 1 条 3 图作品）+ 4 条纯文本 + 1 条短视频；其中 1 条 `FRIENDS`、1 条 `PRIVATE`。
时间偏移固定，保证演示当天「最新排序」「近 7 日趋势」都有内容。

| 新增 | 说明 |
| :--- | :--- |
| `...0719` 多图作品 | 3 张图（`...060f`–`...0611`），V005 `sort_order=0/1/2`，详情与封面同序 |
| `...071a` 短视频 | `...0612`，`play_mode=RANGE`、`cover_url=/images/post-18.jpg`、`raw_url=/videos/demo-01.mp4`；包 2 Range 已合入 |

## 依赖与 deferred

| 样本 | 依赖 | 当前处理 |
| :--- | :--- | :--- |
| 短视频播放 | 包 2 的 Range 端点（已合入） | 文件与媒体行已落库，冒烟已启用并断言 206 |
| 评分 / 评论 / 赞藏 | 包 4 的迁移与 PR #40 | 表合入后再补种子，当前不写入 |
| 敏感词 | `V004`（已合入） | 正常写入 |

## 运行

```bash
# 1) 起数据库
docker compose up -d --wait

# 2) 让后端至少启动一次执行 V001–V005（或 make backend-run）
make backend-run

# 3) 一键重置并灌入
scripts/seed.sh

# Windows
pwsh -File scripts/seed.ps1
```

常用参数：

| 参数（sh / ps1） | 作用 |
| :--- | :--- |
| `--strict` / `-Strict` | 可选依赖缺失或视频样片缺失时判定失败（最终验收用） |
| `--no-reset` / `-NoReset` | 只补插，不清理旧种子 |
| `--storage-dir` / `-StorageDir` | 图片落位目录，默认 `backend/uploads/images` |
| `--video-storage-dir` / `-VideoStorageDir` | 视频落位目录，默认 `backend/uploads/videos` |
| `--via-docker` / `-ViaDocker` | 通过 `docker compose exec postgres psql` 执行，无需本机 psql |
| `--dry-run` / `-DryRun` | 只检查依赖与文件，不连库 |

标称计数：**账号=5 关注=3 作品=20 标签=10 关联=28 媒体=18**；敏感词 3 条。

## 一键演示启动

[`scripts/demo-up.ps1`](../scripts/demo-up.ps1)：`docker compose up -d --wait` → 启动后端并等待 health →
灌种子 → 启动前端（`--host`）。已运行的服务自动复用，失败停在对应阶段并打印日志。

```powershell
powershell -ExecutionPolicy Bypass -File scripts\demo-up.ps1
powershell -ExecutionPolicy Bypass -File scripts\demo-up.ps1 -SkipSeed
powershell -ExecutionPolicy Bypass -File scripts\demo-up.ps1 -Stop
```
