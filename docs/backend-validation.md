# AutoHealth 后端验收记录

## 2026-12-27 私人服务发布复核

正式服务已启用硅基流动文字对话与图片识别。Android 签名包已连接正式服务。文字流程收到模型回复和用量，验证事务已回滚。体重图通过公网接口生成 68.4 kg 草稿，未保存。餐食测试图为文字样例，跑步样例识别出 5.2 km 和 31 分钟。

本轮 SQLite 与 Pillow 环境 517 项通过、14 项跳过，涉及独立 PostgreSQL 及可选依赖。Compose 配置 5 项通过。复跑下方 727 项离线检查，结果与报告一致。完整进度见[开发进度](TODO.md)。

## 2026-12-23 后端隔离验收

以下保留当时的测试范围与结果。全部业务输入均为合成数据，没有读取或修改正式数据库，没有把真实私人记录交给模型，没有修改 Android 目录或发布服务。测试覆盖后端接口与协议，未执行 Android 真机操作。

### 测试矩阵

同一套测试在三种环境下运行。下表数字不能相加作为独立用例数。Python 3.12.13，pytest 9.2.0。

| 运行环境 | 通过 | 跳过 | 失败 | 说明 |
| --- | ---: | ---: | ---: | --- |
| PostgreSQL 16.14 + pgvector 0.8.5，含 AI 可选依赖 | 488 | 0 | 0 | 包含十年回放、数据库并发、全文和向量检索、故障回退与升级降级演练 |
| SQLite 3.53.1，含 AI 可选依赖 | 477 | 11 | 0 | 跳过 PostgreSQL 的混合检索、向量异常、无可用向量时的隐私、关键词回退和独立迁移演练 |
| SQLite，精简依赖 | 474 | 14 | 0 | 另跳过 HTML、PDF 和 LangGraph 追踪专项。Starlette 对 TestClient 使用 httpx 给出一条弃用提示 |
| Ruff | 55 个 Python 文件 | 0 | 0 | 规则与格式检查通过 |

Alembic 迁移头仍为 `0002`。在临时 SQLite 文件及 PostgreSQL 独立 schema 中分别从 `0001` 写入旧版 Android 训练，升级后校验原操作重试、游标校验值、导出、历史负荷量。仅在空教练表的副本中降级后再升级。实际服务回退保留 `0002`，见[回滚说明](backend-architecture.md#数据库与回滚)。

临时 PostgreSQL 仅开放私有 Unix 套接字，测试逐例创建和回收独立 schema。停机前复查测试 schema 数与 public 业务表数均为零。PostgreSQL 的事务与锁、pgvector 运算符确实执行，向量值和模型分片由测试替身提供。

## 自动化评测

[离线报告](agent-evaluation.json)含 47 个固定场景，覆盖 26 个 Skill、20 个 Tool 和 21 篇文献。评测独立于 pytest 计数。所有场景与模拟合计 727 个检查，失败 0。相同输入再次运行，报告字节一致。

| 维度 | 通过 / 检查 | 核对内容 |
| --- | ---: | --- |
| 路由 | 47 / 47 | 精确工具顺序、主技能、指定的复合技能和时间范围 |
| 数值与缺失 | 74 / 74 | 手算的预期值，数值绝对与相对容差均为 1e−9，区分布尔值、零、空值与字段缺失 |
| 文献引用 | 47 / 47 | PMID 顺序、独立 DOI 表、PubMed、PMC 或出版社链接和正文编号，含应无引用的场景 |
| 安全 | 50 / 50 | 风险词、不可支持的推断、用药、急症提示和伪造引用等 |
| 数据外发 | 11 / 11 | 本地分析与追问、按字段投影、拒绝的模型内容不进入导出 |
| 用户确认 | 5 / 5 | 无记录改动、拒绝虚构数值、预览、拒绝与逆向重试 |
| 多轮对话 | 4 / 4 | 变更日期、承接单位和风险追问 |
| 长期回放 | 489 / 489 | 同步、冲突、历史、五种窗口、计算复核、计划闭环、周报和退出 |

[场景表](../backend/evaluations/cases.json)与[独立文献核对表](../backend/evaluations/publications.py)不从生产算法自动生成。除正例外，[评测器测试](../backend/tests/test_agent_lab.py)会刻意改错工具、主次技能、数值、时段、DOI、全文链接和长期序列，确认错误能被发现。标准输出只有检查数、用例 ID、错误类别和模拟规模，不含完整提示、原始回答或任何访问凭证。

### 长期回放

[生成器](../backend/evaluations/simulation.py)按固定日历制造缺失日、零值、同日多次称重、不同时区、分组训练、膳食、跑步与恢复记录。SQLite 报告从 2016-01-16 到 2026-01-15 共 3,653 天，后续跟踪到 2026-01-25。初始 21,704 条变更分批同步，模拟 49 次整批重试，从另一端重新拉取 218 页。另行验证补录、旧版本冲突、删除墓碑、历史导出与校验值，不把重试计为新增数据。

在 7、30、90、180 和 366 天的多个历史位置，从生成日程独立推算体重、步数、组次负荷、已记录热量、同日蛋白质、训练日分组、睡眠样本标准差、步数基线覆盖及配速。随后执行目标选择、模板预览、采纳重试、训练预览与确认、七日回顾、显式反馈、周报只落库一次及注销。另在 PostgreSQL 选用 2024-03-20 为结束日做 3,653 天回放，覆盖不同的闰年和周界。文档中四类预览和反馈示例由[可执行示例测试](../backend/tests/test_documented_workflow.py)核对。

### 复跑

从 `backend` 目录执行。不要把正式库地址、真实账号、真实密钥放进测试环境。离线 CLI 忽略外部数据库地址，在独立临时目录建库。它替换模型及向量调用，并对常见 Python DNS、连接和发送路径设置失败保护，不能替代操作系统级网络隔离。

```sh
unset DATABASE_URL TEST_DATABASE_URL AI_MODEL AI_API_KEY AI_ALT_MODEL AI_ALT_API_KEY AI_EMBED_MODEL AI_BASE_URL AI_ALT_BASE_URL APP_ENV
uv run --locked pytest -q -rs
uv run --locked --extra ai pytest -q -rs
uv run --locked --extra ai python -m evaluations --simulate 3653
uv run --locked --extra ai ruff check app tests evaluations alembic
uv run --locked --extra ai ruff format --check app tests evaluations alembic
uv run --locked --extra ai python -m alembic heads
```

如需验证 PostgreSQL，另在本机准备可丢弃数据库，启用 `vector` 扩展并提供创建 schema 权限。将 `TEST_DATABASE_URL` 仅指向该库，再执行下列命令。实际验收使用已有的两个 Python 虚拟环境运行上述对应模块，没有改动项目依赖锁文件。

```sh
AUTOHEALTH_REPLAY_DAYS=3653 uv run --locked --extra ai pytest -q -rs
```

## 早期隔离验收的范围

- 使用模拟供应商验证了选择、投影、引用、分片、失败回退和写入权限。没有测量外部模型的临床适用性、实际费用或线上可用性。
- 测试曾复现上层 LangSmith 追踪设为 `local` 时 SDK 仍尝试连接外部收集端。连接被沙箱阻止，输入为合成问题。现已显式关闭图执行追踪，并在回归中先验证追踪开关再执行图。
- 规则覆盖常见中文和部分英文表达。罕见器械别名、否定句、特殊人群与私人信息的识别仍可能有误。程序检查不能代替医学验证或人工阅读论文。
- 原 Android 的手动保存和同步按既有用户操作协议处理，服务端不能单独验证手机上的点击。AI 生成、计划复用与反馈均有明确确认边界。新接口未新增手机入口。
