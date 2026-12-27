# AutoHealth 后端架构与接口

适用于 `superagent-2`。单账户、自托管。沿用七类记录、同步包和导出版本。私人部署使用硅基流动文字和视觉模型，Android 已接入对话和单图识别。新增字段由旧客户端忽略。模型配置和知识导入步骤见[智能教练](ai.md)，计量定义见[算法说明](coach-evidence.md)。

## 一次分析如何运行

| 环节 | 代码 | 职责与权限 |
| --- | --- | --- |
| 认证与校验 | [auth.py](../backend/app/auth.py)、[schemas.py](../backend/app/schemas.py) | 从有效访问令牌获取账户和登录会话。拒绝未知请求字段与非法时区。SQLite 登录会话采用随机正整数，避免注销后复用行号而关联旧主题 |
| 请求协调 | [workflow.py](../backend/app/intelligence/workflow.py) | 每次请求创建一个 `SuperAgent`，先检查安全边界，再依次选择技能、读取限定范围、计算和按需检索。可选 LangGraph 编排显式关闭 LangSmith 追踪。本地路径不需要 AI 依赖 |
| 意图与日期 | [skills.py](../backend/app/intelligence/skills.py)、[calendar.py](../backend/app/intelligence/calendar.py) | 按规则组合技能，限制日期与对照期。仅对明确短追问沿用同会话同模型选项最近半小时的一轮主题、动作、字段和时段。每次重读业务记录 |
| 计算 | [analytics.py](../backend/app/analytics.py)、[observations.py](../backend/app/intelligence/observations.py)、[tools.py](../backend/app/intelligence/tools.py)、[metrics.py](../backend/app/intelligence/metrics.py) | 复用原统计函数，按账户、记录类型、指标和时间筛选。`Snapshot` 只在服务端使用。`Finding` 分开保存数值、说明、来源键和限制，计算函数不发网络请求 |
| 事实与引用 | [evidence.py](../backend/app/intelligence/evidence.py)、[knowledge.py](../backend/app/intelligence/knowledge.py) | 审校文献与私人资料分别管理。只有服务器能给出文献编号和公式。知识索引仅为当前账户检索，向量检索故障可退回关键词查询 |
| 受限解释 | [response.py](../backend/app/intelligence/response.py)、[gateway.py](../backend/app/intelligence/gateway.py) | 个人统计由服务器渲染。在线模型最多选择两项当前允许的建议，不能改写结果。一般问答收齐后检查风险、数字与引用，失败时给出本地提示 |
| 训练模板与回顾 | [coaching.py](../backend/app/intelligence/coaching.py) | `PlanDraftAgent` 只从近期明确的一场力量训练形成预览，`PlanReviewAgent` 按原名对照记录与用户反馈。两者均无提交权限 |
| 提议与事务 | [provenance.py](../backend/app/intelligence/provenance.py)、[AI 路由](../backend/app/intelligence/__init__.py)、[store.py](../backend/app/store.py) | 校验原文、单位、相对日期、历史负重和来源版本。锁定账户后处理用户的确认或拒绝。确认成功才经过既有 `Mutation → apply → Change + Receipt` 路径 |
| 独立记忆接口 | [memory.py](../backend/app/memory.py) | `MemoryPort` v1 定义按账户、用途隔离的 `recall / remember / forget`。`DisabledMemory` 默认只返回空结果，拒绝写入和删除。不建记忆表，不从历史自动提炼 |

### 本轮新增技能与工具

下表均可用 `POST /api/v1/ai/analysis` 将示例作为 `text` 提交。一个请求可组合多种技能。目标回顾会依据当前明确选择的目标追加已有工具。查公式时调用同一个文献工具，不读取健康记录。

| 新增 Skill | 主 Tool | 可测试的问法 | 如何核对结果 |
| --- | --- | --- | --- |
| `day_comparison` | `training_day_comparison` | 训练后第二天的睡眠对照 | 检查 `lag_days`、两组的有值天数与差值 |
| `measurements` | `measured_series` | 最近的心率和血氧 | 逐项检查单位、日期与均值，不混入静息心率 |
| `evidence` | `evidence_lookup` | BMI 的公式和依据 | 检查方法、PMID 和引用链接，不显示个人 BMI |
| `goal` | `goal_review` | 我的目标进展 | 检查当前目标、采纳状态、下一步提示与关联工具 |
| `waist` | `waist_ratios` | 腰臀比和腰身比 | 核对同日配对数与最近腰围日期 |
| `energy` | `resting_energy` | 估算我的静息能量消耗 | 核对体重日期、适用条件和估算标记 |
| `sleep_variability` | `sleep_dispersion` | 最近睡眠波动 | 核对有值天数和样本标准差 |
| `pace` | `running_pace` | 近三个月的跑步配速 | 核对同名跑步的配对数及排除数 |
| `effort` | `set_effort` | 卧推每组 RPE | 分开核对逐组与整项的中位数 |
| `baseline` | `personal_baseline` | 体重和睡眠对比个人基线 | 检查本期之前的 28 天及两期实际覆盖 |
| `plan_follow_up` | `plan_review` | 我的训练计划执行情况 | 按激活计划和同名动作核对组数及反馈 |
| `clarify` | 无 | 最近 400 天的睡眠 | 说明日期限制，不默默改成七天统计 |

已有 14 项技能继续提供饮食、每千克蛋白质、恢复、体重、BMI、体脂、步数、计时活动、训练进展、动作、增肌、整体回顾、一般问答和风险处理。它们复用 `food_diary`、`protein_per_kg`、`recovery_signals`、`weight_trend`、`body_mass_index`、`body_fat_log`、`daily_steps`、`timed_activity` 和 `strength_log`。完整注册名称可在 `GET /api/v1/ai/status` 中核对。

### 数据离开服务器的边界

- `POST /ai/analysis` 和 `GET /ai/evidence` 始终在服务器计算。前者不读聊天上下文，不保存问答和运行，也不检索用户文档。后者只读内置文献。
- `POST /ai/chat`、`POST /ai/parse`、`POST /ai/knowledge` 支持可选字段 `local_only: true`，必须是布尔值。此处的“本地”指自托管后端，数据仍从设备发到该后端。聊天保留问答与运行，解析保留待审草案或失败状态，文档保留关键词索引。只需一次无历史分析时使用 `/ai/analysis`。
- 本地对话不调用生成模型、向量模型或私人知识检索。未配置提供商时，可以显式选择本地聊天。相同主题的短追问继承本地处理限制。切换主题、登录或模型选项时重新判断。需要稳定限制时，每个请求都应带 `local_only: true`，不要只依赖对“只在本地”等措辞的识别。
- 在线时，模型可以接收当次原文和按主题投影后的必要摘要。营养只发送所问字段的合计，其他值置空。恢复只选择对应睡眠、静息心率和心率变异性。训练只选训练天数、已知负荷小计、所需时长等。计划生成可以看到预置名单内出现过的动作。不会主动附加原始逐组数据、姓名、生日、档案、备注、计划标题或整段历史。用户直接写入问题的内容可能随之发出。
- 有统计发现时，模型不接收私人资料正文。一般问答中只有显式要求查阅的资料才可能发送，且不能是仅本地资料。不允许引用模型实际未收到的私人段落。`reference_types` 区分 `private` 与 `reviewed`，运行历史仅保留后者。原始私人文档、聊天、计划和草案仍可在授权导出及备份中出现。
- 既有 `AI_EMBED_MODEL` 配置允许向量化导入内容。显式本地文档、匹配到联系方式或凭证的文档不参与向量化，后续也不会把正文放入生成提示。外部查询向量限主模型、明确查资料或单个预置动作名。还需具备 pgvector 及当前账户同模型的非本地向量，否则只走关键词检索。隐私匹配不能识别所有敏感信息。关闭追踪的依据见 [LangSmith SDK 文档](https://docs.langchain.com/langsmith/trace-without-env-vars)，部署方仍应控制代理、第三方日志和网络策略。

## 兼容接口

下列接口均位于 `/api/v1` 下，需要原有 Bearer 认证。响应使用 `Cache-Control: no-store`。登录、业务记录和同步接口详见[后端 README](../backend/README.md)和[v0.1.2 协议](v0.1.2.md)。

| 请求 | 语义及兼容性 |
| --- | --- |
| `GET /ai/status` | 保留 `enabled / alternative / skills / embedding`，增加 `version / agents / tools / evidence_edition / long_term_memory`。`enabled` 表示在线模型配置状态，`photo` 表示可选图片配置已开启 |
| `POST /ai/photo` | [照片记录](ai.md#照片记录)需要逐次同意，返回单条临时编辑草稿，不生成服务器待确认建议。用户核对后走现有记录同步 |
| `POST /ai/analysis` | `text` 必填，`timezone` 默认 `Asia/Shanghai`，`mode` 支持 `chat / weekly`。返回技能、工具、日期、指标、说明和来源。无数据可返回 `null`，风险和不支持的日期只返回提示 |
| `GET /ai/evidence` | 返回版本、19 项方法及相关论文。可用 `?tool=running_pace` 筛选，未知方法返回 404。`evidence_lookup` 本身不属于计算方法 |
| `POST /ai/chat` | 兼容原 SSE 的 `delta → result` 或 `error`。统计文字可先显示，一般模型段落经整段检查后按原分片回放。命中风险提示或明确要求本地处理时不需要模型。其余请求未配置在线模型时返回 503 |
| `POST /ai/parse` | 原有 `workout / nutrition / plan` 之外增加 `health`。成功只产生 `pending` 预览，缺失、日期或单位不明确、超出支持格式及风险情况返回 422。外部调用异常返回 502 |
| `POST /ai/confirm` | `id` 为提议 UUID，`accept` 必须为布尔值。相同决策重试返回原结果，相反决策、来源变化或版本冲突返回 409。无权访问或未知提议返回 404 |
| `GET /ai/history`、`GET /ai/runs` | 最近 50 条问答、独立筛选的至多 50 条待确认建议、最近 50 条运行。运行状态区分正常、回退、无效及失败，不保存提供商错误正文 |
| `GET /ai/interventions` | 保留 `baseline / after`，增加 `review / feedback`。回顾返回观察起止日、阶段、计划现状、同名动作结果、反馈版本与下一步提示 |
| `POST /ai/interventions/{record_id}/feedback` | 只接受计划记录 UUID、显式确认、幂等操作 UUID、反馈版本和限定枚举。写入该计划采纳时的教练条目，不修改训练或同步游标 |
| `GET /ai/knowledge`、`POST /ai/knowledge` | 保留原文档清单和导入格式。POST 增加可选 `local_only`。重复导入仍会追加片段 |

### 可复制的合成请求

同一会话先向 `/ai/analysis` 发送下列请求，即可看到 `start / end / tools / metrics / references`。按日志日期分组，输出的“未记录训练”不能当作实际休息日。

```json
{"text":"近三个月训练日和休息日的蛋白质和睡眠","timezone":"Asia/Shanghai"}
```

以下是分别发给 `/ai/parse` 的四个独立请求。预览前不会自动补齐未知值。训练模板需要近十四天同名训练。明确的本地录入只支持规定格式的单条数据，无法解析时保持本地并返回 422。

```jsonl
{"kind":"health","text":"昨天体重70.5kg"}
{"kind":"workout","text":"卧推60kg 3×8","local_only":true}
{"kind":"nutrition","text":"早餐豆浆，80千卡，蛋白质5克，脂肪0克","local_only":true}
{"kind":"plan","text":"按最近一次卧推记录生成计划","local_only":true}
```

用户核对原文、日期、单位与预览后再提交 `/ai/confirm`。以下 UUID 仅是占位示例，实际使用预览返回的 `id`。拒绝时把 `accept` 设为 `false`。

```json
{"id":"00000000-0000-4000-8000-000000000123","accept":true}
```

计划采纳后，使用确认结果中的 `record_id` 提交反馈，不要使用提议的 `id`。初始 `base_version` 为 0，后续用上次返回的 `version`，每个新决定使用新的 `op_id`。可选 `on_track / too_easy / too_hard / not_attempted / discomfort`。

```json
{"op_id":"00000000-0000-4000-8000-000000000124","base_version":0,"confirmed":true,"experience":"too_hard"}
```

## 写入、冲突与回退

1. **生成预览。** 每个记录数值必须由原文中的字段和单位支持。对无法判断的单条数据保留缺失或拒绝预览。只保存草案与运行状态，健康游标不动。新生成的训练模板提议会同时保存来源记录 ID 和版本。
2. **确认或拒绝。** 按现有同步写入顺序锁定账户，再锁定提议。确认时复查结构、来源版本、近期同名负重和有效反馈。复用模板还会重选训练场次，发现新增组、不同场次或证据过期时要求重新预览。不修改待采纳内容。旧版未带来源版本的草案仍可核对后手动确认，无法追补原始生成证据，建议优先拒绝存疑旧稿。
3. **原子写入。** 接受时复用提议 ID 作为操作 ID，健康记录、变更、操作回执、采纳时的统计基线和决策共同提交。拒绝不产生健康变更。已确认记录后来被用户删除时，重放旧确认只返回原回执，不会恢复记录。已有手动 CRUD 和同步仍是用户主动保存的写入边界，兼容旧包，服务器不能由旧协议证明具体的界面点击。
4. **回顾与反馈。** 采纳日记为 D，基线是 D−6 至 D，观察期为 D+1 至 D+7。`observing` 表示观察中，`last_day` 当天兼容旧客户端开放 `after`，当日数据可能还会变，D+8 起为 `complete`。这些是日志日期，补录可改变回顾结果。反馈版本独立递增，重复请求返回原结果，载荷改变或过期版本返回 409。计划归档、删除或内容与采纳快照不符后，不再接收该快照的新反馈。原反馈仍可查看，不自动用于改过的模板。任一仍匹配的激活计划最新反馈为 `discomfort` 时，新的 AI 计划预览和确认受阻。用户应先处理不适，不会自动调整负重。
5. **周报。** 已有可选任务按北京时间周日 20 时以后检查，15 分钟租约，每周最多三次尝试。模型等待期间释放数据库连接。写入前复查租约归属，同一事务更新周报完成标记、聊天与运行。中断后允许重试，过期任务不能覆盖新结果。该机制防止重复落库，不能保证供应商只计费一次。本轮未启用任何实际定时任务。

在线计划提议限制每个同名动作合计至多 5 组、每组至多 20 次、整份至多 20 组，用来拒绝失控的结构化输出。这些是预览大小的工程上限，不代表推荐训练量、安全剂量或论文结论。手工记录、旧记录和本地原样复用不受这组输出限制。

### 数据库与回滚

- 迁移头为 `0003`。新表 `invitations` 仅保存邀请码摘要和失效时间。`users` 解除了单账号限制，初始账号仍为 ID 1，只有该账号可以生成邀请码。可选的自动周报仍只服务于初始账号。新增追问元数据、来源版本和反馈保存在现有 `coach_items.content` JSON。健康记录继续使用原有 `records / changes / receipts`。导出 `schema_version=1`。
- 服务回退前保留一致性备份，在隔离副本核对记录总量、最新游标、回执、待审建议及计划快照。暂停可能写入的 API 和周报任务，回退到已验证的后端构建，**保持数据库在 0003**。已有新账号时只允许使用支持多账号的镜像。不得运行会删掉 `coach_items` 的 `alembic downgrade 0001`。旧服务不包含新增的保护规则，回退时应保持 AI 写入入口关闭，避免采纳尚未复核的新草案。
- 在隔离副本复查登录、旧请求重试、增量同步、导出和只读统计。若数据库本身发生问题，先保留故障快照，按获准的恢复流程操作。回退服务并不会撤销已获用户确认的健康记录。旧备份恢复后按[v0.1.2 协议](v0.1.2.md)处理游标不符与本地待传记录。
- 已在 SQLite 和 PostgreSQL 一次性测试库演练 `0001 → 0003 → 0001 → 0003`，降级时无注册账号且教练表为空。该演练证明旧业务记录可读，不表示含真实教练数据的库可以无损降级。详见[验收记录](backend-validation.md)。
