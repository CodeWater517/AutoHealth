# AutoHealth 智能教练

[架构与请求示例](backend-architecture.md) · [算法说明](coach-evidence.md) · [文献与适用范围](literature.md) · [评测结果](backend-validation.md) · [后端路线图](roadmap.md)

## SuperAgent 对话流程

后端使用一个主管协调多个技能。代码在 [workflow.py](../backend/app/intelligence/workflow.py)、[skills.py](../backend/app/intelligence/skills.py) 和 [tools.py](../backend/app/intelligence/tools.py)。模型没有执行 SQL、自由调用工具或直接写入记录的权限。

1. 先检查风险表达，命中时只返回本地提示。解析接口会拒绝这类请求，不生成待确认建议。
2. 根据本轮文字、日期和请求模式选择一个或多个技能。例子是“最近卧推有进步吗，睡眠和蛋白质呢”，会合并力量、恢复、饮食分析。未识别出健康主题时不读取个人业务记录。后端采用明确的词语和短句规则，可能无法理解复杂否定或隐含意图。
3. 只有明确追问才尝试继承同一登录会话、同一模型选项最近 30 分钟内上一轮的主题、日期和动作名。切换主题重新选择数据。周报独立运行。每次重新读取当前有效记录，不向模型回放历史问答。
4. 工具按名单执行并去重。需要在线解释时再检索资料，并按字段筛选发送内容。完整安装使用 LangGraph，硅基流动轻量安装执行相同的路由、分析和按需检索步骤。
5. 统计回答先通过 SSE 的 `delta` 发送服务器计算的文字与文献编号。需要在线补充时，模型只能从服务器给出的选项里选一至两条建议。选择无效或请求失败时保留统计，在运行记录里标记原因。普通问答先收齐模型输出，核对引用、数字及部分风险表达后再返回。最后一个 `result` 包含技能、工具、日期和文献标识。

已登录用户可单独调用 `POST /api/v1/ai/analysis` 核对结果。此接口不需要密钥、没有模型费用，不查对话记忆，不写入运行历史。详见[计算方法、文献与验证边界](coach-evidence.md)。

## 硅基流动

当前私人部署使用 `INSTALL_AI=siliconflow`，填入 `AI_BASE_URL=https://api.siliconflow.cn/v1`、`AI_MODEL=Qwen/Qwen3-30B-A3B-Instruct-2507`、`AI_PHOTO_MODEL=Qwen/Qwen3-VL-30B-A3B-Instruct` 和 `AI_PHOTO_ENABLED=true`。两种模型使用同一服务端 `AI_API_KEY`。只把密钥放入正式服务器受保护的环境配置，轮换后重新创建 API 容器。

轻量镜像使用 HTTPX 直接访问硅基流动的对话接口，使用 Pillow 校验图片。文字结构化任务使用 [JSON 模式](https://docs.siliconflow.cn/docs/userguide/guides/json-mode)。视觉请求由提示词指定字段，返回结果通过单一 JSON 对象、类型、字段和取值校验。额外的向量检索、文档处理与后台周报仍需完整依赖和单独配置。

## 按需启用

在线模型和后台周报默认关闭。日常记录、统计和同步可以独立使用。启用前，由账户所有者决定是否允许所选模型供应商处理下节列出的数据。启用后台周报也意味着允许系统在周日自动发送相应上下文。

独立分析和文献查询无需任何外部配置。`/ai/chat`、`/ai/parse` 和 `/ai/knowledge` 可显式传入 `local_only: true`。这会把处理限定在自托管服务器。普通聊天仍会保存历史，格式不支持的本地解析返回 422，不会尝试外部模型。需要避免保存问答时请使用 `/ai/analysis`。长期记忆接口默认关闭，不自动学习聊天和反馈。

在服务器的 `infra/.env` 中设置以下值，并保持文件权限为 `0600`。模型与密钥由服务器管理。客户端可以在服务端已配置的模型之间选择。

| 变量 | 用途 |
| --- | --- |
| `INSTALL_AI=true` | 构建包含模型、检索及文档处理依赖的 API 镜像 |
| `AI_MODEL`、`AI_API_KEY` | 配置主生成模型及其密钥 |
| `AI_PHOTO_ENABLED=true` | 单独允许图片识别，默认关闭。可用 `AI_PHOTO_MODEL` 单独指定同一供应商的视觉模型，留空时沿用主模型 |
| `AI_BASE_URL` | 可选的主模型 HTTPS 地址，留空使用供应商默认地址 |
| `AI_EMBED_MODEL` | 可选的向量模型，使用主模型的供应商连接配置 |
| `AI_ALT_MODEL`、`AI_ALT_API_KEY`、`AI_ALT_BASE_URL` | 可选的备用模型及密钥，客户端以 `alt: true` 请求。自定义地址使用 HTTPS |
| `ENABLE_WORKER=true` | 启用 Compose 的 `worker` profile 并启动自动周报，需同时配置主模型 |

在部署根目录按原有模式重新运行 `bash infra/deploy.sh internal` 或 `bash infra/deploy.sh public`。从已登录的客户端检查 `GET /api/v1/ai/status`。该接口显示配置可用性，供应商连通性需通过一次经账户所有者同意的实际请求验证。禁用周报时将 `ENABLE_WORKER` 改为 `false` 后重新部署。停用模型调用时，清空主模型、备用模型和向量模型配置，关闭周报并重新部署。

## 照片记录

Android 在「＋ → 拍照记录 / 从相册选择」和「AI 教练」共用一条图片处理路径。单次选一张图，允许附说明。原图上限 24 MB，手机先按图片方向处理并重编码 JPEG，长边最多 1,600 像素。使用[系统选图器](https://developer.android.com/training/data-storage/shared/photo-picker)和系统相机，不申请整库访问。应用私有缓存只供预览与恢复草稿，移除或保存后清理，过期文件在下次进入时清理。系统相机或相册自身可能保留副本。

1. 本机回顾只提供对照填写。通过「＋」或在线教练调用图片识别时，先检查服务端能力。旧服务器、断网、未安装 AI 依赖或未开图片开关均可手填。已选择原记录进行补充时，照片始终只供本机对照。
2. 已登录的客户端只有在点击「同意并识别」后才向 `POST /api/v1/ai/photo` 提交图片。请求包含 `consent: true`、不带 URL 前缀的 Base64 字段 `jpeg`、可选的 `text`、`timezone` 及 `kind`。类型为 `auto`、`nutrition`、`workout` 或 `health`。单张 JPEG 上限 1,500,000 字节。服务器用 Pillow 再校验并去除元数据，拒绝外部图片地址。说明中明确要求离线处理或命中隐私与风险规则时，不发给模型。**图片中的人脸、证件和可见文字不会自动遮挡，请在发送前自行移除。**
3. 只有配置的视觉模型接收本次图文，不带历史、知识库或训练计划。切换文字备用模型不影响识图。格式参考 [LiteLLM 图片输入](https://docs.litellm.ai/docs/completion/vision)。服务器只接受限定的单条字段，营养可以估算，测量和运动只允许转录，无法核对真实性。不可用返回 503，图片、说明或结果不符合要求返回 422，供应商异常可返回 502。
4. 日期由服务器根据说明和手机时区确定。没有明确日期时预填今天，可以改。支持「昨天」「前天」和完整的 `YYYY-MM-DD`，一条说明中有不同日期、未来时间或意图不明时请手填。照片上的日期不会直接写进记录。
5. 新版手机先读 `GET /api/v1/ai/status` 的 `photo_items`。支持时，饮食和自动识别请求附 `itemize: true`。识别到餐食后，响应在 `data` 外返回临时 `foods` 列表（1–16 项）。每项含 `name`、`grams`（可食克数，未知为 null，饮品用毫升）和 `confidence`（high、medium、low）。服务端校验模型输出，拒绝额外字段。分项模式由手机[匹配食物库并计算](food-presets.md#照片核对)，不从模型取整餐合计。包装营养标签、训练和健康仍走单条草稿。旧手机不发送该参数，旧服务器不声明此能力，两者均沿用原流程。
6. 返回的 `kind`、`data` 和可选的 `foods` 仅用于手机编辑器。服务器只保留运行状态、模型和用量等信息，识别接口不写入饮食记录、对话或建议库。用户确认保存后，普通同步会保存餐食明细，含原识别名称、估重、识别把握、校正后用量与营养范围，不含照片、补充说明或模型原始报文。点击「停止等待」无法撤回已经发出的内容。供应商的留存策略需另行确认。停用时关闭图片开关并重新部署服务，不影响文字教练与原有记录。

## 模型会收到的数据

| 操作 | 可能发送给所选供应商的内容 |
| --- | --- |
| 照片识别 | 用户逐次同意的单张图片和补充说明，由视觉模型处理。图片中的文字仍可能包含个人信息 |
| 教练问答 | 用户输入、分析时段和按主题挑选的摘要，例如营养汇总、按日筛选的恢复指标、计时活动天数和时长。没有统计结果且用户明确要求参考笔记或资料时，可能附上筛选后的资料标题和原文片段 |
| 服务器本地分析 | 体重趋势、按体重折算蛋白质、BMI、体脂率、步数、围度、静息能量、实测序列、睡眠波动、配速、RPE、个人基线、训练日分组、目标、计划回顾、公式查询、显式两期对比和超出最近七天的历史分析等留在服务器。默认在线入口仍检查模型是否已配置，显式本地模式无需启用模型 |
| 增肌与训练进步问答 | 按主题提供训练天数、训练量及适用的时长汇总。摘要不附原始逐组数据、目标原文或计划标题。用户在问题中主动填写的内容仍可能随原文发送 |
| 训练或饮食解析 | 用户原文与用于解释日期的本地日期。在线计划生成还可能使用训练摘要和匹配的动作名称。测量记录解析和按已有记录复用计划在本地完成 |
| 教练周报 | 最近七天的训练天数、总训练量及时长、计时活动汇总、营养汇总和按日筛选的恢复指标。周报不附加原始训练明细、目标或计划标题 |
| 向量检索 | 启用向量模型时，导入的资料片段可能交给向量供应商。命中隐私规则的文档仅在本地索引。主模型仅在问题匹配预设动作名或明确要求查阅资料时尝试向量查询，备用模型只使用本地全文检索 |

口令和会话令牌保留在应用的认证流程中。用户主动输入的内容及导入资料仍可能包含敏感信息，提交前可删除这些字段。供应商的数据留存、使用范围和地区以账户所有者选择的服务条款为准。服务器保留对话、待确认建议、运行状态、引用信息与知识片段，授权导出和数据库备份可包含这些数据。

## 建议审核与周报

训练、饮食、测量和计划建议先进入待确认状态。查看原文与建议后，可以接受或拒绝。接受时才生成对应的同步记录。对于已采纳计划，系统保存批准日及此前六天的统计作为基线，并汇总批准日之后七个日历日的记录。按提议时区进入第七天后即可查看后续统计，该日可能尚未结束。第八天起 `review.phase` 标为 `complete`。`/ai/interventions/{record_id}/feedback` 接受用户明确确认的反馈，旧版本反馈只用于原采纳快照。

后台 Worker 以北京时间每五分钟检查一次，周日 20:00 后尝试生成当周周报。数据库租约防止重复处理。每个周日最多尝试三次，失败后等待租约到期再试。若已生成本地统计且仅模型补充说明失败，按 `fallback` 保存报告，当周不重复生成。结果可以在 `GET /api/v1/ai/history` 查看，`GET /api/v1/ai/runs` 提供模型、技能、工具、文献标识、耗时、状态及供应商返回的 token 总数等信息。模型为 `local` 的记录表示该轮没有请求外部模型。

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

已登录用户也可以通过 `POST /api/v1/ai/knowledge` 提交 `title`、`source` 和纯文本 `content`，再通过同一路径的 GET 查看文档与片段数。资料仅用于本地时，在命令行增加 `--local-only`，或在请求中增加 `"local_only":true`。此限制适用于本次导入的片段，不会撤回先前导入或发送的资料。连续导入同一文件会追加片段。回复的引用可包含标题、出处与页码。

PostgreSQL 结合关键词排名和 pgvector 余弦距离检索。新建数据库由初始化脚本安装 `vector` 扩展。已有数据库卷应先检查扩展，如有需要由数据库管理员在目标库执行 `CREATE EXTENSION IF NOT EXISTS vector;`。未配置向量模型时使用关键词检索。更换向量模型后，旧资料仍可通过关键词命中。若需为旧资料启用新向量，需重新索引相关内容。

## 本地评估

在 `backend` 目录运行。

```bash
uv sync --locked --extra ai
uv run --locked --extra ai pytest -q
uv run --locked --extra ai python -m evaluations --simulate 730
```

默认使用临时 SQLite 文件，PostgreSQL 混合检索用例在此模式下跳过。要覆盖 pgvector，在可丢弃的 PostgreSQL 测试库预先由管理员启用 `vector`，通过 `TEST_DATABASE_URL` 提供连接串。测试账号需要创建 schema 的权限。测试分别创建并清理随机命名的 schema，应始终使用独立测试库。

评估使用固定输入和模拟供应商响应，覆盖文档提取、混合检索、计划确认和拒绝、干预前后的窗口、流式用量与异常，以及发送给模型的上下文字段范围。供应商实际可用性、费用、回答与引用质量、训练建议的适用性，需要用经过授权的样本单独评估。干预前后的记录窗口只提供观察数据，因果判断需要额外证据。
