# Issue #156 Closed Decisions

已定稿，后续实现与审查不翻旧账。

## 范围

- `existingTags` 最多 10 项；每项非空白，按 Bean Validation `@Size` 的 UTF-16 口径最多 50 字。非法请求返回 `400 / 10400`，不消耗配额、不调用上游。
- 标题、正文、评论的提示词截断按 Unicode 码点执行，不产生孤立 UTF-16 代理项；不承诺 grapheme cluster 完整。推荐标签的 20 字上限同样按码点判断。
- `existingTags` 不并入 12000 码点标题/正文预算，由 `10 × 50` 输入上限约束；提示词最坏因此多 500 码点，在代码注释写明。
- 配额预扣返回绑定发起瞬间完整 Redis Key 的句柄；成功才计费，任何失败（包括 `Error`）通过 `finally` 尝试对原 Key 条件 `DECR`。退额不重算日期、不改 TTL、不创建负值 Key。
- 预扣或退额各自使用 Redis Lua 原子执行。Redis 预扣不可用时不调用上游；退额不可用只记录日志，不伪装退额成功。本 Issue 不引入持久流水、WAL、checkpoint 或对账系统。
- 模型最终可见输出（推荐标签、润色正文、摘要、正文/评论总结）任一命中 `HIGH` 或 `NORMAL` 敏感词，整单返回 `503 / 60002` 并退额；不返回命中词或部分结果。
- JSON 提取优先识别正文任意位置的 ```` ```json ```` 围栏，支持大小写与 CRLF；无围栏时沿用原首尾 `{...}` 回退。不做多候选 salvage 或自动重试。
- 网络超时与线程中断分开：只有异常链中的 `InterruptedException` 才恢复中断标志，`InterruptedIOException` / `SocketTimeoutException` 不主动置位。退额前清除中断标志，结束后恢复，避免补偿被等待操作打断。
- 跨零点通过 `AiQuotaService` 测试时钟接缝验证，断言外部 HTTP 行为，不等待真实时间。
- 自动门禁使用本地伪上游，保证确定性；真实模型检查只通过显式 `--with-llm` 开关运行，不读取宿主机 `.env` 判断断言，不进入默认冒烟。
- 不新增依赖、应用配置、数据库表、迁移或错误码。复用 `400 / 10400`、`429 / 60001`、`503 / 60002`。

## 文件边界

允许改动：AI 模块 4 个生产文件、`AiAssistServiceTest`、`AiModuleIT`、`tests/smoke/smoke.py`、本文件，以及生成后的 `openapi.json` / Orval 产物。

冻结：`ErrorCode`、`GlobalExceptionHandler`、AI Controller 与响应 DTO、moderation 公开门面、post/interaction AI 查询接口、`application.yml`、迁移和架构测试。

## 验证

- 单测：非法标签、码点截断、JSON 围栏、输出敏感词、超时/真实中断对照、普通异常与 `Error` 退额。
- 集成：真实 MockMvc + Redis + 本地伪上游，验证失败退额、跨零点只退原日、敏感词整单 503、非法输入零消耗。
- 门禁：`make check`、`make backend-it`、`make verify`。契约由导出器与 Orval 生成，禁止手改。
