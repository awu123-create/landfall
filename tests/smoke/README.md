# 接口冒烟脚本（Sprint-1）

[`smoke.py`](./smoke.py) 是工作包 8 的接口级快速回归脚本，只依赖 Python 3 标准库，断网可用。
它按「已合入的必须断言、未合入的显式 SKIP」运行，避免把没实现的接口算成通过。

## 用法

```bash
# 默认连接 http://127.0.0.1:8080，使用种子账号 seed_yufeng
python tests/smoke/smoke.py

# 指定地址、严格模式（SKIP 也算失败）并留存报告
python tests/smoke/smoke.py --base-url http://127.0.0.1:8080 --strict --json report.json

# 自定义账号
python tests/smoke/smoke.py --username seed_haiyan --password 'Seed@12345'  # pragma: allowlist secret
```

参数：

| 参数 | 默认 | 说明 |
| :--- | :--- | :--- |
| `--base-url` | `http://127.0.0.1:8080` | 后端地址 |
| `--username` / `--password` | `seed_yufeng` / `Seed@12345` | 演示账号，需先执行 `scripts/seed.sh` |
| `--admin-username` / `--admin-password` | `admin` / `Admin123456` | 后台账号，来自 `.env.example` 的 `BOOTSTRAP_ADMIN_*` |
| `--timeout` | `5` | 单请求超时秒数 |
| `--strict` | 关闭 | 把 SKIP 视为失败，用于功能冻结后的门禁 |
| `--json <path>` | 关闭 | 输出机器可读报告，便于周四冻结留档 |

退出码：`0` 无 FAIL；`1` 存在 FAIL 或服务不可达；`2` 参数/环境错误。

## 用例与依赖

| # | 用例 | 端点 | 依赖 |
| :--- | :--- | :--- | :--- |
| 1 | 健康检查 + 统一信封 + `X-Trace-Id` | `GET /api/v1/public/health` | 已合入 |
| 2 | 种子账号登录、返回 `OpaqueToken` 与 `ROLE_USER` | `POST /api/v1/auth/login` | 已合入（需先灌种子） |
| 3 | 当前用户信息 | `GET /api/v1/auth/me` | 已合入 |
| 4 | 未登录访问受保护接口 → `401` / `20001` | `GET /api/v1/auth/me` | 已合入 |
| 5 | 重复用户名 / 重复邮箱 / 非法参数注册被拒 | `POST /api/v1/auth/register` | 已合入（`20101` / `20102` / `10400`） |
| 6 | 错误口令登录被拒 | `POST /api/v1/auth/login` | 已合入（`20103`） |
| 7 | 普通用户访问后台被拒 | `GET /api/v1/admin/stats/overview` | 已合入（后台准入守卫 `20007`） |
| 8 | 公开个人主页 + 粉丝/关注列表 | `GET /api/v1/public/users/{userId}/{profile,followers,following}` | 已合入（包 5 social） |
| 9 | 关注幂等 + 取消关注 | `POST/DELETE /api/v1/users/{userId}/follow` | 已合入（包 5 social） |
| 10 | 发现流首页非空且按最新倒序 | `GET /api/v1/public/posts` | 包 3 `#24`，未合入则 SKIP |
| 11 | 作品详情字段齐全 | `GET /api/v1/public/posts/{postId}` | 包 3 `#24`，未合入则 SKIP |
| 12 | 发布纯文本作品返回 `postId` | `POST /api/v1/posts` | 包 2 V003 / PR #44，未合入则 SKIP |
| 13 | 媒体图片字节流 | `GET /api/v1/public/media/{assetId}/raw` | 包 2 V003 / PR #44，未合入则 SKIP |
| 14 | 管理员统计接口字段齐全 | `GET /api/v1/admin/stats/overview` | 已合入（包 7 stat） |
| 15 | 退出登录后旧令牌立即失效 | `POST /api/v1/auth/logout` + `GET /me` | 已合入 |

说明：

- 用例 9 会先把 `seed_yufeng → seed_linjian` 的关注关系补上（种子初始就是单向关注），再取消关注；跑完会恢复初始关系。
- 用例 12 每执行一次会真实创建一条标题为「冒烟脚本发布测试」的公开作品，属于预期行为；演示前可在后台删除。
- 用例 10/11/12/13 若接口返回 `404` + `10404`（或媒体 404），说明该切片尚未合入，记为 SKIP 并注明依赖。
- 全部断言只比对 HTTP 状态码与业务 `code`，不匹配 `message` 文案（见 `docs/standards/api-contract.md`）。

## 与周四冻结 / 周五彩排的关系

执行顺序与门禁清单见 [`docs/testing/sprint-01-freeze-and-rehearsal.md`](../../docs/testing/sprint-01-freeze-and-rehearsal.md)：
周四中午跑一次（允许 SKIP），冻结后以 `--strict` 跑一次（不允许 SKIP），报告作为周五演示的留档证据。
