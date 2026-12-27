# AutoHealth 循证文献索引

版本 `2026-12-23`。本版收录 21 篇有 PMID 和 DOI 的论文，其中 14 篇附已核对的 PMC 全文。点中文题名可打开 PMC 或出版社原文入口，出版社页面可能需要订阅。中文题名用于快速定位研究主题，正式题名与作者列表以 PubMed 收录为准。

按工具找依据时，可直接查[方法对照表](#方法对照表)，或登录后请求 `GET /api/v1/ai/evidence?tool=resting_energy`。每次问答还会列出本次实际引用的文献。用户上传的笔记不会出现在这份索引中。

## 论文与适用边界

| 文献键 | 研究与原文 | PMID | DOI | 支持范围和局限 |
| --- | --- | --- | --- | --- |
| `activity` | [WHO / Bull 等 (2020) · 身体活动与久坐指南](https://pmc.ncbi.nlm.nih.gov/articles/PMC7719906/) | [33239350](https://pubmed.ncbi.nlm.nih.gov/33239350/) | [10.1136/bjsports-2020-102955](https://doi.org/10.1136/bjsports-2020-102955) | 成人每周有氧活动的一般参考为中等强度 150–300 分钟，或高强度 75–150 分钟，或等效组合。未记录强度时无法判断达标情况。 |
| `activity_sleep` | [Atoui 等 (2021) · 身体活动与睡眠的日间联系系统综述](https://doi.org/10.1016/j.smrv.2021.101426) | [33571893](https://pubmed.ncbi.nlm.nih.gov/33571893/) | [10.1016/j.smrv.2021.101426](https://doi.org/10.1016/j.smrv.2021.101426) | 成人日间研究中关联方向与分析层次有差异。按日志日分组不能确定先后顺序或个体因果。 |
| `anthropometry` | [Minetto 等 (2022) · 围度测量及腰身比、腰臀比](https://pmc.ncbi.nlm.nih.gov/articles/PMC9224732/) | [35743690](https://pubmed.ncbi.nlm.nih.gov/35743690/) | [10.3390/jpm12060906](https://doi.org/10.3390/jpm12060906) | 同单位下围度比值无量纲。测量位置和方法影响结果，不输出风险或体脂估计。 |
| `bmi` | [Nuttall (2015) · BMI 的计算与解释限制](https://pmc.ncbi.nlm.nih.gov/articles/PMC4890841/) | [27340299](https://pubmed.ncbi.nlm.nih.gov/27340299/) | [10.1097/NT.0000000000000092](https://doi.org/10.1097/NT.0000000000000092) | 体重千克数除以身高米数的平方。BMI 无法区分脂肪和肌肉，不能据此诊断。 |
| `diary` | [Rossato 与 Fuchs (2014) · 短期膳食记录误差](https://pmc.ncbi.nlm.nih.gov/articles/PMC4211566/) | [25372176](https://pubmed.ncbi.nlm.nih.gov/25372176/) | [10.1590/S0034-8910.2014048005154](https://doi.org/10.1590/S0034-8910.2014048005154) | 短期膳食自报存在漏记、估量误差和日间波动。仅解释已记录部分，不推断习惯摄入。 |
| `effort` | [Helms 等 (2016) · 抗阻训练主观用力程度的记录](https://pmc.ncbi.nlm.nih.gov/articles/PMC4961270/) | [27531969](https://pubmed.ncbi.nlm.nih.gov/27531969/) | [10.1519/SSC.0000000000000218](https://doi.org/10.1519/SSC.0000000000000218) | 主观用力程度随量表与训练经验变化。只汇总实际填报的 RPE，不假定使用特定量表或反推剩余次数。 |
| `heart` | [Buchheit (2014) · 用心率指标监测训练状态](https://pmc.ncbi.nlm.nih.gov/articles/PMC3936188/) | [24578692](https://pubmed.ncbi.nlm.nih.gov/24578692/) | [10.3389/fphys.2014.00073](https://doi.org/10.3389/fphys.2014.00073) | 心率指标受设备、采样条件和指标定义影响，需结合主观感受和训练记录，不能单独判定疲劳。 |
| `impedance` | [Kyle 等 (2004) · 生物电阻抗法的应用与局限](https://doi.org/10.1016/j.clnu.2004.09.012) | [15556267](https://pubmed.ncbi.nlm.nih.gov/15556267/) | [10.1016/j.clnu.2004.09.012](https://doi.org/10.1016/j.clnu.2004.09.012) | 若使用生物电阻抗秤，水合状态和设备算法会影响估算值，注意保持测量条件一致。 |
| `mifflin` | [Mifflin 等 (1990) · 健康人静息能量消耗预测方程](https://doi.org/10.1093/ajcn/51.2.241) | [2305711](https://pubmed.ncbi.nlm.nih.gov/2305711/) | [10.1093/ajcn/51.2.241](https://doi.org/10.1093/ajcn/51.2.241) | 源自 498 位 19–78 岁健康成人的回归。估算静息能量消耗，不能代替间接测热、全天消耗或饮食处方。 |
| `monitoring` | [Harkin 等 (2016) · 目标进展监测的实验研究荟萃分析](https://doi.org/10.1037/bul0000025) | [26479070](https://pubmed.ncbi.nlm.nih.gov/26479070/) | [10.1037/bul0000025](https://doi.org/10.1037/bul0000025) | 跨行为研究支持记录和回顾目标进展，未验证本应用的观察窗口、动作匹配或个人效果。 |
| `oximetry` | [Jubran (2015) · 脉搏血氧测量原理与局限](https://pmc.ncbi.nlm.nih.gov/articles/PMC4504215/) | [26179876](https://pubmed.ncbi.nlm.nih.gov/26179876/) | [10.1186/s13054-015-0984-8](https://doi.org/10.1186/s13054-015-0984-8) | 活动、末梢灌注和设备会影响血氧估计。不能仅凭设备读数排除健康问题。 |
| `pace` | [Dong 与 Li (2026) · 马拉松分段配速的计量](https://pmc.ncbi.nlm.nih.gov/articles/PMC13379030/) | [42467613](https://pubmed.ncbi.nlm.nih.gov/42467613/) | [10.1371/journal.pone.0352808](https://doi.org/10.1371/journal.pone.0352808) | 配速按用时除以距离。仅借用计量定义，路况、暂停和测距误差限制比较，不预测成绩。 |
| `protein` | [Morton 等 (2018) · 抗阻训练与蛋白质摄入，图 5](https://pmc.ncbi.nlm.nih.gov/articles/PMC5867436/) | [28698222](https://pubmed.ncbi.nlm.nih.gov/28698222/) | [10.1136/bjsports-2017-097608](https://doi.org/10.1136/bjsports-2017-097608) | 健康成人抗阻训练研究按每日每千克体重的总蛋白质摄入分析瘦体重变化。分段回归的拐点不确定，不能用作个人达标线。 |
| `pulse` | [Zhang 等 (2020) · 腕式光电心率设备效度系统综述](https://doi.org/10.1080/02640414.2020.1767348) | [32552580](https://pubmed.ncbi.nlm.nih.gov/32552580/) | [10.1080/02640414.2020.1767348](https://doi.org/10.1080/02640414.2020.1767348) | 腕式设备的误差因活动和测量条件而异。普通心率不等于静息心率，不能据此开具运动处方。 |
| `resistance` | [ACSM (2026) · 健康成人抗阻训练立场声明](https://pmc.ncbi.nlm.nih.gov/articles/PMC12965823/) | [41843416](https://pubmed.ncbi.nlm.nih.gov/41843416/) | [10.1249/MSS.0000000000003897](https://doi.org/10.1249/MSS.0000000000003897) | 健康成人抗阻训练应结合目标和训练经历。关注每周训练频率和组数，不要把所有动作总组数当作单个肌群的训练量，也不要求每组都练到力竭。 |
| `sleep` | [AASM / SRS (2015) · 健康成人睡眠时长共识](https://pmc.ncbi.nlm.nih.gov/articles/PMC4434546/) | [26039963](https://pubmed.ncbi.nlm.nih.gov/26039963/) | [10.5665/sleep.4716](https://doi.org/10.5665/sleep.4716) | 18–60 岁健康成人的一般参考为规律地每晚睡足 7 小时。日记录可能含午睡，不能判断睡眠质量或诊断疾病。 |
| `sleep_variation` | [Qin 与 Chee (2024) · 睡眠规律性的计量方法综述](https://pmc.ncbi.nlm.nih.gov/articles/PMC11145062/) | [38831959](https://pubmed.ncbi.nlm.nih.gov/38831959/) | [10.2147/NSS.S452033](https://doi.org/10.2147/NSS.S452033) | 中老年人综述讨论个体内标准差。仅借用描述方法，睡眠时长波动不等于睡眠质量或睡眠规律指数。 |
| `steps` | [Fuller 等 (2020) · 可穿戴设备的步数及能耗测量效度](https://pmc.ncbi.nlm.nih.gov/articles/PMC7509623/) | [32897239](https://pubmed.ncbi.nlm.nih.gov/32897239/) | [10.2196/18694](https://doi.org/10.2196/18694) | 计步的可靠性受设备和使用条件影响。仅描述有记录日的步数，不据此换算能量消耗。 |
| `training_food` | [Erdman 等 (2013) · 训练与休息日的膳食记录比较](https://doi.org/10.1123/ijsnem.23.3.210) | [23114732](https://pubmed.ncbi.nlm.nih.gov/23114732/) | [10.1123/ijsnem.23.3.210](https://doi.org/10.1123/ijsnem.23.3.210) | 加拿大高水平运动员的短期自报饮食对照。仅借用按日比较思路，未记录训练不能当作休息日。 |
| `volume` | [McBride 等 (2009) · 抗阻训练量的计量方法](https://doi.org/10.1519/JSC.0b013e31818efdfe) | [19130641](https://pubmed.ncbi.nlm.nih.gov/19130641/) | [10.1519/JSC.0b013e31818efdfe](https://doi.org/10.1519/JSC.0b013e31818efdfe) | 外负荷量按各组外加重量乘次数求和。自重、移动距离和动作差异会影响解释。 |
| `weight` | [Orsama 等 (2014) · 一周内的体重波动](https://pmc.ncbi.nlm.nih.gov/articles/PMC5644907/) | [24504358](https://pubmed.ncbi.nlm.nih.gov/24504358/) | [10.1159/000356147](https://doi.org/10.1159/000356147) | 观察研究发现体重可随星期波动。短期变化不能区分脂肪、水分和其他成分。 |

## 方法对照表

一项方法可以使用多篇论文。API 列出所有可能适用的条目，单次回答会按实际指标缩小范围。仅查询方法时使用 `evidence_lookup`，不作用户数据计算。

| 工具 | 公式与统计定义 | 适用对象 | 限制 | 文献键 |
| --- | --- | --- | --- | --- |
| `body_fat_log` | 每日末次已录体脂率百分数的算术平均。 | 有直接读数的人 | 不反推体脂，注意水合状态与设备。 | `impedance` |
| `body_mass_index` | 最近体重 kg ÷ (档案身高 cm ÷ 100)²。 | 有身高和本期体重的人 | 不区分肌肉和脂肪，不套用人群分类。 | `bmi` |
| `daily_steps` | 日总数累加，均值只除以记录天数。 | 有每日总数的人 | 分段记录、漏戴和设备误差会影响结果。 | `steps` |
| `food_diary` | 每项记录日均 = 已填数值之和 ÷ 该项有值的日期数。 | 有饮食记录的人 | 未知值跳过，零值计入，漏餐可能造成低估。 | `diary` |
| `goal_review` | 以当前明确选择的目标匹配体重均值、同名训练量或计时活动时长。 | 已选择记录目标的人 | 仅辅助自我监测，不推断训练效果或目标达成率。 | `monitoring` |
| `measured_series` | 分指标取每天最后一个读数，报告最新值、有值天数与算术平均。 | 有同类测量记录的人 | 不混用普通与静息心率，不根据设备读数作诊断或运动许可。 | `pulse`、`oximetry`、`impedance`、`anthropometry` |
| `personal_baseline` | 逐项取本期每日末次均值，减去此前 28 天该项有值日均值，并列出样本数。 | 同一人、同条件的连续记录 | 28 天是观察窗口，未设医学阈值，不预测状态。 | `weight`、`sleep_variation`、`heart`、`steps` |
| `plan_review` | 按计划中的动作原名核对观察期内有记录的天数、组数与已填外负荷量。 | 有已采纳或激活计划的人 | 同名不等于执行计划，漏记不等于未训练，不能归因。 | `monitoring`、`resistance`、`volume` |
| `protein_per_kg` | 同日蛋白质合计 g ÷ 当日体重 kg，再对配对日取平均。 | 有同日记录的人，研究对象为健康抗阻训练成人 | 配对是产品规则，漏记时不判断是否充足。 | `protein` |
| `recovery_signals` | 每日末次读数分项求均值，另计睡眠时长不足 7 小时的记录日。 | 睡眠参考限 18–60 岁健康成人，心率仅描述记录 | 设备与协议不明，不能判定训练许可。 | `sleep`、`heart` |
| `resting_energy` | REE (kcal/天) = 10 × 体重 kg + 6.25 × 身高 cm − 5 × 周岁 + 常数，男 +5，女 −161。 | 原研究 19–78 岁健康成人 | 按称重日计算周岁，档案类别需适用。不能当作全天消耗、饮食目标或实测值。 | `mifflin` |
| `running_pace` | 同名跑步的有效配对总分钟数 ÷ 对应总千米数，单位为分钟/千米。 | 有用时和正距离的跑步记录 | 不混合不同项目，不能消除路况、暂停及测距误差。 | `pace` |
| `set_effort` | 按动作分别取逐组 RPE 中位数和条目 RPE 中位数，各只统计已填值。 | 使用相同量表的抗阻训练记录 | 不把整项读数复制到每组，不反推剩余次数或疲劳。 | `effort` |
| `sleep_dispersion` | 有值日的样本标准差 = √[Σ(时长 − 均值)² ÷ (天数 − 1)]。 | 至少两个记录日，仅描述时长 | 日记录可能含午睡，短窗口与工作日分布影响波动，不能判断睡眠质量。 | `sleep_variation` |
| `strength_log` | 同名动作各组外加重量 kg × 次数后求和，简写再乘组数。 | 有抗阻训练记录的人 | 不同设备和动作幅度会影响比较，训练量变化不等于力量增长。 | `volume`、`resistance` |
| `timed_activity` | 非力量计时条目的分钟数及已填千米数分别求和。 | 有计时条目的人 | 项目强度未知，不能评估指南达标。 | `activity` |
| `training_day_comparison` | 按当天或前一天是否有训练记录分组，差值为有训练记录组的有值日均值减去另一组的有值日均值。 | 有训练及睡眠或饮食记录的人 | 未记录训练不等于休息。日记存在缺失和时间错位，差值不能说明因果。 | `activity_sleep`、`training_food`、`diary` |
| `waist_ratios` | 腰身比 = 腰围 ÷ 身高，腰臀比 = 同日腰围 ÷ 臀围，各输入均为厘米。 | 有可比围度测量的人 | 测量位置和协议须一致，缺少同日读数不计算腰臀比，不做风险分层。 | `anthropometry` |
| `weight_trend` | 每期均值 = 每日末次体重之和 ÷ 有值天数，变化率 = 均值差 ÷ 前期均值 × 100%。 | 有体重读数的人 | 不补缺失日，波动无法解释身体成分。 | `weight` |

## 原文定位与勘误

- Mifflin 等在[原文摘要](https://pubmed.ncbi.nlm.nih.gov/2305711/)同时给出原始多元回归及分组简化式。服务端采用简化式，系数为 10、6.25、−5，常数项按原研究分组确定。
- 腰身比和腰臀比可在 [Minetto 等综述](https://pmc.ncbi.nlm.nih.gov/articles/PMC9224732/)中检索 “waist-to-height ratio” 和 “waist-to-hip ratio”。[WHO 腰围和腰臀比专家咨询报告](https://www.who.int/publications/i/item/9789241501491)说明测量位置和方法的重要性。
- 配速定义见 [Dong 与 Li 论文第 6 页式（2）](https://journals.plos.org/plosone/article/file?id=10.1371/journal.pone.0352808&type=printable#page=6)。只采用时间与距离的比例，不采用论文中的样本排除阈值或成绩模型。
- [Morton 等论文图 5](https://bjsm.bmj.com/content/bjsports/52/6/376.full.pdf#page=7)是人群分析。另见[利益冲突披露更正](https://pmc.ncbi.nlm.nih.gov/articles/PMC7513243/)（[PMID 32943392](https://pubmed.ncbi.nlm.nih.gov/32943392/)，[DOI 10.1136/bjsports-2017-097608corr1](https://doi.org/10.1136/bjsports-2017-097608corr1)）。更正单独列示，不计入算法文献总数。

## 专业机构与安全资料

- [WHO 身体活动说明](https://www.who.int/europe/news-room/fact-sheets/item/physical-activity)区分活动强度。[ACSM 2026 立场说明](https://acsm.org/resistance-training-guidelines-update-2026/)强调按训练经历和目标调整。应用没有可靠的分强度数据或动作技术评估，不据此推荐个人负荷。
- [WHO 营养与健康生活方式说明](https://www.who.int/europe/news-room/fact-sheets/item/nutrition---maintaining-a-healthy-lifestyle)收录 BMI 定义。应用只做数值计算。
- [FDA 脉搏血氧仪说明](https://www.fda.gov/consumers/consumer-updates/pulse-oximeter-basics)介绍仪器误差与症状判断的边界。设备数值不能替代专业评估。
- 本地风险文字提示参考 NHS 的[胸痛](https://www.nhs.uk/symptoms/chest-pain/)、[心脏急症](https://www.nhs.uk/conditions/heart-attack/)、[晕厥](https://www.nhs.uk/symptoms/fainting/)和[卒中症状](https://www.nhs.uk/conditions/stroke/symptoms/)。规则没有分诊模型的验证数据，不用于排除紧急情况。

## 维护方式

新增或替换算法前，先从原文核对单位、适用人群、研究类型、公式页码及勘误。把结论边界写入[知识库](../backend/app/intelligence/evidence.py)和[算法说明](coach-evidence.md)。在[独立核对表](../backend/evaluations/publications.py)录入研究标识，在[固定场景](../backend/evaluations/cases.json)增加手算预期及错误引用反例。测试逐条检查本文的原文链接、DOI、PMID、公式与限制，无法自动确认论文是否撤稿或仍适用于新场景。
