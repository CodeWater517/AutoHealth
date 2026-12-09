# AutoHealth 智能教练

## 按需启用

智能教练和后台周报默认关闭。日常记录、统计和同步可以独立使用。启用前，由账户所有者决定是否允许所选模型供应商处理下节列出的数据。启用后台周报也意味着允许系统在周日自动发送相应上下文。

在服务器的 `infra/.env` 中设置以下值，并保持文件权限为 `0600`。模型与密钥由服务器管理。客户端可以在服务端已配置的模型之间选择。

| 变量 | 用途 |
| --- | --- |
| `INSTALL_AI=true` | 构建包含模型、检索及文档处理依赖的 API 镜像 |
| `AI_MODEL`、`AI_API_KEY` | 配置主生成模型及其密钥 |
| `AI_BASE_URL` | 可选的主模型 HTTPS 地址，留空使用供应商默认地址 |
| `AI_EMBED_MODEL` | 可选的向量模型，使用主模型的供应商连接配置 |
| `AI_ALT_MODEL`、`AI_ALT_API_KEY`、`AI_ALT_BASE_URL` | 可选的备用模型及密钥，客户端以 `alt: true` 请求。自定义地址使用 HTTPS |
| `ENABLE_WORKER=true` | 启用 Compose 的 `worker` profile 并启动自动周报，需同时配置主模型 |

在部署根目录按原有模式重新运行 `bash infra/deploy.sh internal` 或 `bash infra/deploy.sh public`。从已登录的客户端检查 `GET /api/v1/ai/status`。该接口显示配置可用性，供应商连通性需通过一次经账户所有者同意的实际请求验证。禁用周报时将 `ENABLE_WORKER` 改为 `false` 后重新部署。停用模型调用时，清空主模型、备用模型和向量模型配置，关闭周报并重新部署。

## 模型会收到的数据

| 操作 | 可能发送给所选供应商的内容 |
| --- | --- |
| 教练问答 | 用户输入、按主题挑选的上下文、最多四段相关知识资料。动作技术问答的记录摘要为空，饮食问答使用最近七天的营养汇总，恢复问答使用训练天数、时长和每日允许的恢复指标（睡眠时长、静息心率、心率变异性） |
| 增肌与训练进步问答 | 对应的七天训练汇总、最多 120 字符的目标、最近 14 天内最多 20 条训练的指定字段，以及最近三个已采纳计划的标题。每条训练最多发送前 12 组明细 |
| 训练或饮食解析 | 用户原文与用于解释日期的本地日期。计划生成还会使用按主题挑选的记录上下文 |
| 教练周报 | 最近七天的训练天数、总训练量及时长、营养汇总和按日筛选的恢复指标。选中的主题也会决定是否附上训练明细、目标及计划标题 |
| 向量检索 | 启用向量模型时，导入的原文分段和主模型的检索查询会交给向量供应商。备用模型只使用本地全文检索，比较两种模型时会分别发送两次请求 |

口令和会话令牌保留在应用的认证流程中。用户主动输入的内容及导入资料仍可能包含敏感信息，提交前可删除这些字段。供应商的数据留存、使用范围和地区以账户所有者选择的服务条款为准。服务器保留对话、待确认建议、运行状态、引用信息与知识片段，授权导出和数据库备份可包含这些数据。

## 建议审核与周报

模型生成的训练、饮食和计划建议先进入待确认状态。查看原文与建议后，可以接受或拒绝。接受时才生成对应的同步记录。对于已采纳计划，系统保存批准日及此前六天的统计作为基线，并汇总批准日之后七个日历日的记录。按提议时区进入第七天后，即可查看后续统计。

后台 Worker 以北京时间每五分钟检查一次，周日 20:00 后尝试生成当周周报。数据库租约防止重复处理。每个周日最多尝试三次，失败后等待租约到期再试。结果可以在 `GET /api/v1/ai/history` 查看，`GET /api/v1/ai/runs` 提供模型、主题、耗时、状态及供应商返回的 token 总数等信息。

在部署根目录检查 Worker 状态，宿主机重启后按需重新启动。

```bash
docker compose --env-file infra/.env -f infra/compose.yaml --profile worker ps
docker compose --env-file infra/.env -f infra/compose.yaml --profile worker up -d --no-build worker
```

Worker 的容器探活只检查数据库连通性。排查周报时同时查看运行历史与 Worker 日志。部署细节见[单机部署与恢复](../infra/README.md)。

## 知识资料导入

导入命令接受本机的文本型 PDF、UTF-8 Markdown 和已保存的 HTML。PDF 按页提取文字，扫描件需先进行 OCR。HTML 提取页面文字前会去掉脚本、样式和导航元素。从可信来源保存文件，并尽量保留原始出处供核对。

在开发环境进入 `backend`，设置指向目标数据库的 `DATABASE_URL`，并确保单用户账户和迁移已经初始化。命令以文件名生成标题，`--source` 用于填写可追溯的出处，输出写入的片段数。

```bash
uv sync --locked --extra ai
uv run --locked --extra ai python -m app.intelligence.knowledge /path/to/handbook.pdf --source '手册及版次'
uv run --locked --extra ai python -m app.intelligence.knowledge /path/to/notes.md --source '个人训练笔记'
uv run --locked --extra ai python -m app.intelligence.knowledge /path/to/article.html --source '文章原网址'
```

在服务器端，从部署根目录以只读挂载导入。请将示例目录替换为实际资料目录，并确保容器用户可读该文件。

```bash
docker compose --env-file infra/.env -f infra/compose.yaml run --rm --no-deps -T \
  -v /path/to/private-knowledge:/knowledge:ro api \
  python -m app.intelligence.knowledge /knowledge/handbook.pdf --source '手册及版次'
```

已登录用户也可以通过 `POST /api/v1/ai/knowledge` 提交 `title`、`source` 和纯文本 `content`，再通过同一路径的 GET 查看文档与片段数。连续导入同一文件会追加片段。回复的引用可包含标题、出处与页码。

PostgreSQL 结合关键词排名和 pgvector 余弦距离检索。新建数据库由初始化脚本安装 `vector` 扩展。已有数据库卷应先检查扩展，如有需要由数据库管理员在目标库执行 `CREATE EXTENSION IF NOT EXISTS vector;`。未配置向量模型时使用关键词检索。更换向量模型后，旧资料仍可通过关键词命中。若需为旧资料启用新向量，需重新索引相关内容。

## 本地评估

在 `backend` 目录运行。

```bash
uv sync --locked --extra ai
uv run --locked --extra ai pytest -q tests/test_evaluations.py
```

默认使用临时 SQLite 文件，PostgreSQL 混合检索用例在此模式下跳过。要覆盖 pgvector，在可丢弃的 PostgreSQL 测试库预先由管理员启用 `vector`，通过 `TEST_DATABASE_URL` 提供连接串。测试账号需要创建 schema 的权限。测试分别创建并清理随机命名的 schema，应始终使用独立测试库。

评估使用固定输入和模拟供应商响应，覆盖文档提取、混合检索、计划确认和拒绝、干预前后的窗口、流式用量与异常，以及发送给模型的上下文字段范围。供应商实际可用性、费用、回答与引用质量、训练建议的适用性，需要用经过授权的样本单独评估。干预前后的记录窗口只提供观察数据，因果判断需要额外证据。
