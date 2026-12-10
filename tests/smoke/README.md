# 接口冒烟脚本（Sprint-2）

[`smoke.py`](./smoke.py) 是工作包 8 的接口级快速回归脚本，只依赖 Python 3 标准库，断网可用。
按「已合入的必须断言、未合入的显式 SKIP」运行，避免把没实现的接口算成通过。

## 用法

```bash
# 默认 core：当前已合入接口，目标零 SKIP
python tests/smoke/smoke.py

# 指定地址并留存 JSON + Markdown 报告
python tests/smoke/smoke.py --base-url http://127.0.0.1:8080 --json report.json --markdown report.md

# full：与 core 当前等价；视频 Range、点赞收藏等依赖合入后再启用
python tests/smoke/smoke.py --profile full --strict --markdown report.md

# 自定义账号
python tests/smoke/smoke.py --username seed_haiyan --password 'Seed@12345'  # pragma: allowlist secret
```

参数：

| 参数 | 默认 | 说明 |
| :--- | :--- | :--- |
| `--base-url` | `http://127.0.0.1:8080` | 后端地址 |
| `--username` / `--password` | `seed_yufeng` / `Seed@12345` | 演示账号，需先执行 `scripts/seed.sh` |
| `--admin-username` / `--admin-password` | `admin` / `Admin123456` | 后台账号（bootstrap） |
| `--timeout` | `5` | 单请求超时秒数 |
| `--profile` | `core` | `core`=当前已合入接口；`full` 预留依赖合入后的扩展用例 |
| `--strict` | 关闭 | 把 SKIP 视为失败，用于冻结后门禁 |
| `--json <path>` | 关闭 | 输出机器可读报告 |
| `--markdown <path>` | 关闭 | 输出可读 Markdown 报告 |

退出码：`0` 无 FAIL；`1` 存在 FAIL 或服务不可达；`2` 参数/环境错误。
SKIP 默认不导致非零退出；`--strict` 下视为失败。

## 用例分组

| 组 | 用例 | 依赖 |
| :--- | :--- | :--- |
| 基础 | 健康检查、信封、`X-Trace-Id`、登录/me/登出、错误口令、重复注册、后台越权 | 已合入 |
| 公开读 | 发现流（LATEST/HOT/TOP_RATED/RECOMMEND）、详情、关键词 + 标签 + 类型 + 日期组合检索 | 已合入 |
| 我的/关注流 | `GET /posts/mine`、`GET /posts/following` | 已合入 |
| 账号 | 资料编辑（改昵称后恢复）、修改密码（旧密码失效/新密码可登录/恢复） | 已合入 |
| 后台 | 用户搜索、封禁/解封（`20004`）、内置角色删除被拒（`70001`）、权限树、敏感词列表与命中检测 | 已合入 |
| 敏感词边界 | 用种子 HIGH 词发帖被拦截（`30004`） | 已合入（需灌种子 v2） |
| 统计 | 统计看板一期 + 二期字段（topTags/类型占比/高分榜） | 已合入 |
| 媒体 | 图片字节流 200；视频 Range 206 | 视频 Range 依赖包 2（当前暂不执行） |
| 互动 | 点赞/收藏/评分/评论 | 依赖包 4（当前暂不执行） |
| 发布/编辑/删除 | 纯文本发布已覆盖；编辑/删除依赖包 2 | 部分待合入 |

## 说明

- 破坏性用例（封禁、改密、资料编辑）只操作 `seed_smoke`，并在用例内恢复，不碰演示账号；
- `case_publish` 每执行一次会真实创建一条「冒烟脚本发布测试」作品，属于预期行为；
- 敏感词用例依赖种子 v2 的 `违禁词样本`；未灌种子 v2 时会失败，而不是 SKIP；
- 断言只比对 HTTP 状态码与业务 `code`，不匹配 `message` 文案（见 `docs/standards/api-contract.md`）。

## 与冻结/彩排的关系

执行顺序见 [`sprint-02-freeze-and-rehearsal.md`](../../docs/testing/sprint-02-freeze-and-rehearsal.md)：
冻结前跑 `--profile core`（目标零 SKIP）；视频 Range 与互动用例在包 2/包 4 合入后启用，
届时再用 `--profile full --strict` 做最终门禁，报告作为彩排留档证据。
