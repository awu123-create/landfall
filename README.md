# Landfall（见屿）

面向图文、单视频与纯文本创作的多媒体社区系统，包含 Spring Boot 3（Java 21）模块化单体后端与 Vue 3 / TypeScript 双前端工作区。

## 仓库结构

```text
landfall/
├── backend/                 # Java 21 + Spring Boot 3.4.5（Flyway 迁移、MyBatis-Plus、Sa-Token、AWS S3 SDK v2）
├── frontend/                # pnpm workspace（Node >= 22，pnpm 12.23.0）
│   ├── packages/shared/     # OpenAPI 3.1 快照、Orval 生成客户端与 Axios mutator
│   ├── packages/ui/         # Tailwind CSS v4 语义主题与无业务基础组件原语
│   ├── apps/web-user/       # 用户端 Vue 3 应用（端口 5173）
│   └── apps/web-admin/      # 管理后台 Vue 3 应用（端口 5174）
├── seed/                    # 确定性演示图片/短视频素材及离线生成脚本
├── scripts/                 # 演示数据 HTTP 注入脚本（seed.py）与热路径压测脚本（benchmark.py）
├── tests/smoke/             # 全栈黑盒端到端冒烟验证脚本（smoke.py）
├── docs/                    # ARCHITECTURE.md、agents/ 协作约定与 specs/ 早期规划存档
├── docker-compose.yml       # 6 容器主站编排（PostgreSQL 16 + Redis 7 + MinIO + 后端 + 双前端；media-worker 为可选 profile）
└── Makefile                 # 本地开发与 CI 共用的统一命令入口
```

## 全栈一键体验与端到端验证

仅需安装 **Docker Compose** 与 **Python 3**：

```bash
make up      # 先清空旧数据卷，全新构建并启动全栈 6 个容器，等待全部健康检查就绪
make seed    # 通过真实后端 HTTP API 与 MinIO 预签名直传注入全套演示数据
make smoke   # 运行零 SKIP 全栈端到端黑盒冒烟验证（自动还原测试现场）
```

访问入口（默认口令见 [`.env.example`](./.env.example) 与 `scripts/seed.py` 输出）：
- 用户端：`http://localhost:5173`（演示账号 `seed_yufeng` / `Seed@12345`）
- 管理后台：`http://localhost:5174`（超级管理员 `admin` / `Admin123456`，审核员 `seed_moderator` / `Seed@12345`）
- 后端健康检查与 OpenAPI：`http://localhost:8080/api/v1/public/health`、`http://localhost:8080/swagger-ui.html`
- 清空数据卷并启动 + 重灌演示数据：`make reset`（等价于全新 `make up` + `make seed`）
- 停止容器并删除数据卷：`make down`；清空旧卷并完整验证（含转码 worker 与 HLS 冒烟）：`make verify`
- `make up` / `make verify` / `make reset` 每次都会 `down -v` 清空旧数据卷，不会复用上次遗留的数据或旧密码卷。

## 本地开发（宿主机运行前后端）

环境要求：**Java 21**、**Node.js >= 22**、**pnpm `12.23.0`**（`corepack enable`）、**Docker Compose**、**Python 3**、**`pre-commit` >= 3.2.0**。

```bash
cp .env.example .env
make setup-hooks              # 安装本地 pre-commit 钩子
make infra-up                 # 仅启动 PG 16 + Redis 7 + MinIO（保留数据卷；旧卷密码/库名与 .env 不一致时自动重建）
make backend-run              # 宿主机启动后端（默认 8080）
make frontend-install         # 安装前端工作区依赖
cd frontend && pnpm dev:user  # 宿主机启动用户端（5173）
cd frontend && pnpm dev:admin # 宿主机启动管理后台（5174）
```

## 双机部署（主机 A 主站 + 主机 B media-worker）

默认单机 `make up` 只启动 6 个主站容器；视频转码 worker 在 `profile: worker` 下，可放到另一台机器单独运行。

### 主机 A：主站

1. 在 `.env` 中把对外访问地址改成主机 A 的局域网 IP/域名，并设置强随机 worker 密钥：

```dotenv
S3_PUBLIC_ENDPOINT=http://<HOST_A_IP>:9000
S3_CORS_ALLOW_ORIGIN=http://<HOST_A_IP>:5173,http://<HOST_A_IP>:5174
MEDIA_WORKER_TOKEN=<与主机 B 相同的强随机令牌>
```

> `MEDIA_WORKER_TOKEN` 与 `MEDIA_PLAYLIST_SECRET` 显式配置时至少 32 字符，否则后端启动失败。
> `MEDIA_PLAYLIST_SECRET` 留空时每个后端进程启动生成随机内存密钥：后端重启会让已下发的 `hlsUrl` 失效，多副本必须显式配置相同值。

2. PostgreSQL 与 Redis 默认只绑定回环地址，不要改成 `0.0.0.0`：

```dotenv
DB_BIND_HOST=127.0.0.1
REDIS_BIND_HOST=127.0.0.1
```

3. 启动主站：

```bash
docker compose up -d --build --wait
python scripts/seed.py
```

4. 确认数据库端口没有暴露到局域网：

```bash
docker compose port postgres 5432   # 应为 127.0.0.1:5432
docker compose port redis 6379      # 应为 127.0.0.1:6379
```

主机 A 需要让主机 B/浏览器访问 `8080`（后端）、`9000`（MinIO），以及 `5173/5174`（页面）。

### 主机 B：media-worker

主机 B 只需要 Docker，不需要数据库、Redis 或对象存储凭据（当主机 A 已配置非回环 `S3_PUBLIC_ENDPOINT` 时，后端自动用 `S3_PUBLIC_ENDPOINT` 为 worker 签发预签名地址，无需 `--add-host`）：

```bash
docker build --target media-worker -t landfall-media-worker ./backend

docker run -d --name landfall-media-worker --restart unless-stopped \
  -e BACKEND_URL=http://<HOST_A_IP>:8080 \
  -e MEDIA_WORKER_TOKEN=<与主机 A 相同的强随机令牌> \
  landfall-media-worker
```

### 双路径验证

- **不启动 worker**：上传新视频后详情保持 `playMode=RANGE`，`Range: bytes=0-1023` 返回 `206`；
- **启动 worker**：worker 领单转码后详情变为 `playMode=HLS`，签名 `.m3u8` 可读；
- **停掉 worker**：之后新上传的视频仍按 `RANGE` 播放，主站不受影响。

## 质量门禁命令

```bash
make check          # 免容器全量静态与契约门禁（backend-verify + check-contract + frontend-verify）
make backend-it     # 真容器集成测试与多角色随机状态机对拍（*IT.java，需先执行 make infra-up）
make check-contract # 导出 OpenAPI 快照并重生成前端客户端，校验零漂移
make backend-fmt    # Spotless Java 格式化
make frontend-fmt   # oxfmt 前端格式化
```

## 文档导航

- 架构不变量与选型取舍：[docs/ARCHITECTURE.md](./docs/ARCHITECTURE.md)
- 领域统一词表：[GLOSSARY.md](./GLOSSARY.md)
- 早期规划纲要存档：[docs/specs/design-proposal.md](./docs/specs/design-proposal.md)
