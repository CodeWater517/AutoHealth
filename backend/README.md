# AutoHealth API

Python 3.12、uv 和 PostgreSQL。正式部署由仓库的 infra 目录提供 HTTPS、数据库和进程隔离。以下命令在 backend 目录运行。

## 开发与测试

```sh
uv sync --locked
uv run --locked pytest -q
```

默认测试使用一次性 SQLite 文件。要验证 PostgreSQL 并发，请在独立测试库中为测试用户授予创建 schema 的权限，将 psycopg 连接串放入环境变量 `TEST_DATABASE_URL`，再次运行同一测试命令。每项测试都会创建、使用并清理自己随机命名的 schema。不要指向生产库。

本机联调前配置 `DATABASE_URL`，格式为 `postgresql+psycopg://用户:密码@主机:端口/库名`，用户名和密码中的特殊字符需做 URL 编码。首次初始化从环境读取 `ADMIN_USERNAME` 和 `ADMIN_PASSWORD`，密码为 12–1024 个字符。不要把实际密钥写进命令历史或版本库。

```sh
uv run --locked alembic upgrade head
uv run --locked python -m app.bootstrap
unset ADMIN_USERNAME ADMIN_PASSWORD
uv run --locked uvicorn app.main:app --host 127.0.0.1 --no-access-log
```

重复初始化保留已有账号和密码。开发环境通过 `/docs` 查看 OpenAPI，`APP_ENV=production` 时关闭文档并要求 PostgreSQL。访问 `GET /healthz` 会执行数据库连通性检查。可选模型、向量和文档处理依赖由 `uv sync --locked --extra ai` 安装，后续运行 uv 命令时也附加相同选项。

## 接口

除探活和开发文档，路径都以 `/api/v1` 开头。登录、刷新、注销、七类数据结构和同步格式见[联调协议](../docs/v0.1.2.md)。访问令牌有效 15 分钟，刷新令牌有效 30 天，每次成功刷新都会同时替换两个令牌。连续登录失败 5 次会限制该账号 60 秒。错误响应不回显请求体。

| 操作 | 请求 |
| --- | --- |
| 读取档案 | `GET /profile` |
| 创建或替换档案 | `PUT /profile`，提交 data、base_version 和可选 op_id |
| 删除档案 | `DELETE /profile?base_version=N&op_id=UUID` |
| 查看集合或单项 | `GET /{collection}` 或 `GET /{collection}/{id}` |
| 新建 | `POST /{collection}`，提交 data 和可选 id、op_id |
| 替换 | `PUT /{collection}/{id}`，提交 data、base_version 和可选 op_id |
| 删除 | `DELETE /{collection}/{id}?base_version=N&op_id=UUID` |
| 导出 | `GET /export`，包括当前记录、墓碑、版本历史和智能模块数据，排除账号凭证和会话 |

集合名可取 `goals`、`health`、`exercises`、`workouts`、`plans`、`nutrition`。档案和目标各有一个固定 ID。集合读取忽略墓碑。客户端要安全重试写入时，应自行生成并保存 op_id，保持请求内容不变。创建时 base_version 为 0，后续更新使用上次读取的版本。普通写入发生版本冲突返回 HTTP 409，同步写入则在每项结果中标识 conflict。处理冲突时读取当前记录，确认后使用新 op_id 和新版本提交。

同步按变更顺序分页，每页至多 100 条。一次提交和读取使用同一事务。相同 op_id 始终返回首次结果，变更请求内容会使整个批次回滚。游标超出服务端最新值时返回 409，恢复旧备份后需从 0 重新拉取并处理本地待传记录。导出含敏感历史，即使当前记录已删除，仍需妥善保护导出文件。

## 统计口径

需要按自然语言选择多个指标时，登录后可向 `POST /api/v1/ai/analysis` 提交 `{"text":"近七天蛋白质和睡眠怎么样","timezone":"Asia/Shanghai"}`。该接口不依赖外部模型，不创建对话或健康记录。参见[计算口径与文献](../docs/coach-evidence.md)及[SuperAgent 对话流程](../docs/ai.md#superagent-对话流程)。

`GET /analytics?days=30&end=2026-12-09&timezone=Asia/Shanghai`。默认 7 天，允许 1–366 天，含结束日；未指定结束日时使用所给时区的今天，默认上海时区。记录按其原始本地日期分组。指定测量时间时另存 UTC，未指定时保持未知。夏令时跳过的本地时刻会被拒绝，重复时刻取第一次出现。

- 当天同一指标优先使用最晚明确时间，其次使用仅有日期的记录，同时间取 UUID 降序首条。
- 训练天数按日期去重，场次按 sessionId 去重，未分组的每条训练单独计一次。逐组计算重量乘次数后加总，未分组的力量记录按重量乘组数乘次数。时长和距离分别从分钟、千米换算为秒、米。
- 各营养字段分别对已知值求和，日均值只计算有该字段的日期。没有任何已知值时返回 null，明确记录的零值仍计入统计。
- 体重和恢复指标分别取结束日前含当日的连续 7 天与再往前 7 天，从每天最后一条读数求均值。体重变化率以百分数表示。静息心率、心率变异性和睡眠时长返回两个均值、样本天数和两者之差，不填补缺失天数。

## 可选智能教练

`GET /ai/status` 返回已注册的 Agent、Skill、Tool 和证据版本，`GET /ai/evidence?tool=resting_energy` 可查公式与文献。`POST /ai/chat`、`POST /ai/parse` 和 `POST /ai/knowledge` 可显式传入布尔值 `local_only: true`，限制处理范围到自托管服务器。`POST /ai/analysis` 始终只读且不调用外部模型。

`/ai/parse` 支持训练、饮食、计划及单项测量预览，`/ai/confirm` 接受用户确认或拒绝。计划跟踪沿用 `GET /ai/interventions`，可向 `POST /ai/interventions/{record_id}/feedback` 提交带独立操作 ID、版本及明确确认的反馈。请求示例、隐私边界与兼容性详见[架构和接口](../docs/backend-architecture.md)。

Android 使用 `POST /ai/photo`。需安装 ai 或 siliconflow 依赖、配置视觉模型 `AI_PHOTO_MODEL` 或支持图文的主模型、设置 `AI_PHOTO_ENABLED=true`，并在单次请求中明确同意。返回一条临时草稿。手机预览确认后走原有同步接口。详见[照片记录](../docs/ai.md#照片记录)。

数据库版本 `0003` 支持邀请注册。已有新账号后禁止降至 `0002` 或部署单账号登录代码。服务回退需使用兼容多账号的镜像。仅在没有新账号时可恢复到此前的单账号版本。降至 `0001` 会删除教练表。见[回滚说明](../docs/backend-architecture.md#数据库与回滚)。

在本目录运行离线评测。命令单独创建临时 SQLite 库和模拟供应商，不使用现有账号或模型密钥。可选的 `--simulate` 为 35–3653 天。

```sh
uv run --locked python -m evaluations --simulate 3653
```

完整矩阵和重放结果见[后端验收记录](../docs/backend-validation.md)，研发进度见[开发清单](../docs/TODO.md)。
