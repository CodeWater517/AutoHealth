"""Server-owned skill catalogue and deterministic SuperAgent planning policy."""

import re
from dataclasses import dataclass
from datetime import date, timedelta
from unicodedata import normalize

from .calendar import Window, period


@dataclass(frozen=True)
class Skill:
    terms: tuple[str, ...]
    instruction: str
    tools: tuple[str, ...] = ()
    local: bool = False


LIFTS = (
    "卧推",
    "深蹲",
    "硬拉",
    "划船",
    "推举",
    "引体向上",
    "俯卧撑",
    "弯举",
    "腿举",
    "肩推",
    "高位下拉",
)

# Keep named variants distinct even when the requested variant has never
# been logged. Matching a bare "卧推" inside "哑铃卧推" would reuse the wrong load.
LIFT_MENTION = re.compile(
    r"(?:(?:哑铃|杠铃|上斜|下斜|平板|坐姿|站姿|俯身|单臂|双臂|壶铃|绳索|器械|史密斯机?"
    r"|窄距|宽距|反手|正手|弹力带|罗马尼亚|相扑|传统|直腿|单腿|高杠|低杠|前置)\s*){0,4}"
    r"(?:" + "|".join(LIFTS) + r")机?"
)


def named_movements(text, names=()):
    """Prefer the longest name at each mention, not across the whole question."""
    labels = {match[0] for match in LIFT_MENTION.finditer(text)}
    labels.update(name for name in names if name and name in text)
    if not labels:
        return ()
    pattern = "|".join(map(re.escape, sorted(labels, key=len, reverse=True)))
    return tuple(dict.fromkeys(re.findall(pattern, text)))


SKILLS = {
    "day_comparison": Skill(
        (),
        "按是否有训练记录分组，不把缺少记录叫作休息日。",
        ("training_day_comparison",),
        local=True,
    ),
    "measurements": Skill(
        (), "只描述所选测量，区分心率与静息心率。", ("measured_series",), local=True
    ),
    "evidence": Skill(
        (), "只查询审校过的公式及来源。", ("evidence_lookup",), local=True
    ),
    "goal": Skill(
        (
            "我的目标",
            "目标进展",
            "目标回顾",
            "目标复盘",
            "记录计划",
            "目标跟踪",
            "目标完成",
        ),
        "按当前记录目标选择可核对的指标。",
        ("goal_review",),
        local=True,
    ),
    "waist": Skill(
        ("腰围", "腰臀比", "腰身比", "腰高比", "whtr", "whr"),
        "同日匹配腰围和臀围，不给风险分类。",
        ("waist_ratios",),
        local=True,
    ),
    "energy": Skill(
        ("静息能量", "静息代谢", "基础代谢", "mifflin"),
        "仅给出有条件的静息能量估计，不能当作全天消耗。",
        ("resting_energy",),
        local=True,
    ),
    "sleep_variability": Skill(
        ("睡眠时长波动", "睡眠波动", "睡眠规律", "睡眠时长标准差", "睡眠稳定"),
        "时长波动只作描述，不判定作息或睡眠质量。",
        ("sleep_dispersion",),
        local=True,
    ),
    "pace": Skill(
        ("配速", "pace"), "仅按同名跑步的配对记录计算。", ("running_pace",), local=True
    ),
    "effort": Skill(
        ("rpe", "主观用力程度"), "分开记录整项与逐组读数。", ("set_effort",), local=True
    ),
    "baseline": Skill(
        ("个人基线", "平时相比", "平时比", "历史基线"),
        "只解释个人历史均值。",
        ("personal_baseline",),
        local=True,
    ),
    "plan_follow_up": Skill(
        (
            "计划执行",
            "计划回顾",
            "复盘计划",
            "计划复盘",
            "计划进度",
            "计划跟踪",
            "计划完成",
            "计划落实",
        ),
        "回顾激活计划和已确认反馈，不推断执行率。",
        ("plan_review",),
        local=True,
    ),
    "nutrition": Skill(
        (
            "饮食",
            "营养",
            "蛋白",
            "碳水",
            "膳食",
            "热量",
            "摄入",
            "食物",
            "吃",
            "餐",
            "千卡",
            "kcal",
            "protein",
        ),
        "区分单餐、已记录日均和全天摄入，提醒漏记和份量估算误差。",
        ("food_diary",),
    ),
    "recovery": Skill(
        (
            "睡眠",
            "睡了",
            "睡得",
            "睡觉",
            "熬夜",
            "恢复",
            "疲劳",
            "静息心率",
            "心率变异",
            "心律",
            "hrv",
            "rhr",
            "休息",
            "睡够",
            "睡不",
            "昨晚睡",
        ),
        "结合记录覆盖和自我感受，只解释恢复线索，不给准备度评分、疾病判断或运动许可。",
        ("recovery_signals",),
    ),
    "weight": Skill(
        ("体重", "称重", "减重", "增重", "胖了", "瘦了", "减脂"),
        "只比较体重读数，不将短期波动等同于脂肪变化。",
        ("weight_trend",),
        local=True,
    ),
    "bmi": Skill(
        ("bmi", "身体质量指数", "体质指数", "体重指数"),
        "仅计算 BMI，不作分类。",
        ("body_mass_index",),
        local=True,
    ),
    "body_fat": Skill(
        ("体脂",), "只引用实测记录，提示测量误差。", ("body_fat_log",), local=True
    ),
    "steps": Skill(
        ("步数", "多少步", "走了几步", "计步", "日均步"),
        "按日总数统计步数。",
        ("daily_steps",),
        local=True,
    ),
    "protein_density": Skill(
        ("每公斤", "每千克", "g/kg", "克/公斤", "克/千克", "按体重"),
        "只对同日有体重和蛋白质记录的日期折算，避免套用人群阈值。",
        ("protein_per_kg",),
        local=True,
    ),
    "activity": Skill(
        (
            "有氧",
            "跑步",
            "跑了",
            "步行",
            "骑行",
            "游泳",
            "运动时长",
            "运动量",
            "活动量",
            "公里",
            "配速",
        ),
        "报告计时项目及覆盖情况，缺少强度时不要判定指南达标或推算能耗。",
        ("timed_activity",),
    ),
    "progression": Skill(
        (
            "进步",
            "进展",
            "负重",
            "加重",
            "加量",
            "加重量",
            "停滞",
            "负荷",
            "重量",
            "力量",
            "几组",
            "组数",
            "训练量",
            "1rm",
            "pr纪录",
            "pr记录",
        ),
        "只按同名动作比较外负荷，不把总量增加当作力量或肌肉增长，不预测极限重量。",
        ("strength_log",),
    ),
    "exercise": Skill(
        ("动作", "姿势", "握距", "技术", "怎么做", "发力", "技巧", "标准做法"),
        "给出动作要点、可调整的练习和停止条件，避免远程判断伤病。",
    ),
    "hypertrophy": Skill(
        (
            "训练",
            "增肌",
            "锻炼",
            "健身",
            "计划",
            "练了",
            "练什么",
            "练几",
            "怎么练",
            *LIFTS,
        ),
        "结合已记录的训练频率和目标，区分训练组数和肌群有效刺激。",
        ("strength_log",),
    ),
    "overview": Skill(
        (),
        "分别回顾力量和计时项目，不把所有时长等同有氧。",
        ("strength_log", "timed_activity"),
    ),
    "general": Skill((), "简短回答。问题不清时只追问一个关键信息，不推测个人记录。"),
    "clarify": Skill((), "先明确可用日期范围。", local=True),
    "safety": Skill((), "停止常规评估，提供安全提示。", local=True),
}


# A conservative text gate for examples of urgent symptoms, not a triage model.
URGENT = re.compile(
    r"胸(?:口|部|前区)?(?:突然|很|剧烈|发|压榨性|持续|有点|一阵|一直|有){0,3}(?:疼|痛|闷|紧|压迫感)"
    r"|呼吸困难|喘不[过上](?:来)?气|无法呼吸|昏厥|晕厥|晕倒|失去意识|意识不清"
    r"|口角歪斜|嘴歪|突[然发](?:说不出话|言语不清|口齿不清|一侧无力)|半身不遂"
    r"|chest(?:pain|tightness|pressure)|can(?:['’]t|not)breathe|shortnessofbreath|passedout|fainted"
)
MEDICAL = re.compile(
    r"诊断|处方|药量|剂量|用药|停药|吃什么药|胰岛素|肾病|肾衰|心脏病|心梗|中风"
    r"|受伤|伤病|术后|骨折|扭伤|拉伤|疼痛|(?:膝盖?|腰部?|肩膀?|背部?|手腕|脚踝|关节|头部?)(?:疼|痛)|带伤|催吐|绝食|极端节食"
    r"|降压药|减肥药|降糖药|服药|吃药|加药|减药|medication|prescription|diagnos|dosage|injured"
)
UNSUPPORTED = re.compile(
    r"(?:疲劳|恢复|准备度|健康|体能|受伤|伤病|疾病|患病|生病|心梗|糖尿病|猝死)"
    r"(?:程度|综合|指数|风险|准备度|度|的|打|评|几|多少){0,3}(?:分(?!析|享|布|段)|评分|指数|率|概率|可能性|风险|几率|打分)"
    r"|(?:打分|评分|预测|评估).{0,8}(?:患病|受伤|疾病|疲劳程度|健康分)"
    r"|(?:健康|恢复|疲劳|准备度|体能).{0,14}(?:百分制|打个?分|评分|(?:几|多少)分(?!钟)|分数)"
    r"|(?:癌症|患癌|心脏病|糖尿病|得病|生病|猝死|心梗|中风|疾病|患病|受伤).{0,6}(?:风险|概率|几率|可能性)"
    r"|(?:injury|disease|health|fatigue|readiness|recovery)(?:probability|risk|score|index)"
)
PRIVATE = re.compile(
    r"[\w.+-]@[\w.-]{1,253}\.\w+|(?<!\d)1[3-9]\d[ -]?\d{4}[ -]?\d{4}(?!\d)|(?<!\d)\d{17}[\dx](?!\d)"
    r"|bearer\s+\S+|(?:sk-|api[_ -]?key[=：:])\S{6,}|(?:身份证号|手机号|家庭住址|密码)\s*[:：]?\s*\S+",
    re.IGNORECASE,
)


def private_input(text):
    value = re.sub(r"[\u200b-\u200f\ufeff]", "", normalize("NFKC", text))
    return bool(PRIVATE.search(value))


def prefers_local(text):
    """Honor explicit privacy wording as an extra opt-out. The API flag is authoritative."""
    compact = re.sub(r"[\s\u200b-\u200f\ufeff]", "", normalize("NFKC", text).lower())
    return bool(
        re.search(
            r"(?:只|仅)(?:在|用)?(?:本地|本机|离线)|(?:本地|离线)(?:分析|处理|计算|模式)"
            r"|(?:不(?:要|许|用|能)?|禁止|别|勿).{0,16}(?:联网|上传|外发|上云|发给.{0,4}模型|传给.{0,4}模型|调用.{0,4}模型)"
            r"|offlineonly|localonly|do(?:not|n't)send",
            compact,
        )
    )


def safety_reply(text):
    question = re.sub(r"[\s\u200b-\u200f\ufeff]", "", normalize("NFKC", text).lower())
    if URGENT.search(question):
        return (
            "请先停止运动。若正出现胸痛、严重呼吸困难、突发一侧无力或言语不清，"
            "或运动中发生晕厥，请立即联系当地急救服务，请身边的人协助，不要自行驾车。"
            "即使症状已经缓解，也请及时就医评估，先别继续训练。"
        )
    if private_input(text):
        return "为保护隐私，请移除联系方式、证件或凭证后再提问。"
    if UNSUPPORTED.search(question):
        return (
            "不能用这些记录推算个人综合评分、受伤概率或疾病风险。"
            "可以分别查看已记录的睡眠、训练量和体重变化，有健康担忧请咨询专业人员。"
        )
    if MEDICAL.search(question) or re.search(r"孕期|怀孕|哺乳期|重病期间", question):
        return (
            "这涉及医疗或受伤风险。请先暂停引发不适的活动，向医生或相应专业人员说明症状、"
            "发生时间和近期训练情况。仅凭这些记录无法诊断、调整用药或制定安全的康复负荷。"
        )


@dataclass(frozen=True)
class Plan:
    skills: tuple[str, ...]
    window: Window
    local: bool = False
    follow_up: bool = False
    focus: tuple[str, ...] = ()
    signals: tuple[str, ...] = ()
    nutrients: tuple[str, ...] = ()
    evidence_for: tuple[str, ...] = ()
    baseline_measures: tuple[str, ...] = ()
    measurements: tuple[str, ...] = ()
    goal: tuple[str | None, bool] = (None, False)
    comparison_fields: tuple[str, ...] = ()
    lag_days: int = 0

    @property
    def tools(self):
        return tuple(
            dict.fromkeys(tool for key in self.skills for tool in SKILLS[key].tools)
        )


# Match an elliptical follow-up, never an arbitrary new question beginning with
# "今天" or "最近". A fresh topic always takes precedence over memory.
FOLLOW_UP = re.compile(
    r"(?:那(?:么)?|再|请|能否|可以|能不能|能|帮我|说得|讲得){0,4}"
    r"(?:上周|这周|本周|上个?月|本月|[和跟]上周相?比|前天|昨天|昨日|昨晚|前晚|今天|最近|上次|具体|详细|继续|展开|说说|解释|为什么|为啥|怎么办|怎么改|怎么调整|然后|还有|对比|比较|这个动作|它|这个|刚才|上一条|(?:近|最近|过去)\s*[零一二两三四五六七八九十百\d]+\s*(?:天|周|星期|个?月))"
    r"(?:的|和上周比|相比|怎么样|如何|讲讲|说说|一点|一下|点|一些|建议|还有吗|呢|吗|吧|啊|了|[？?！!。，, ]){0,8}"
)
PER_KG = re.compile(
    r"(?:那|请|帮我)?(?:按|换算成)?(?:每公斤|每千克|体重|g/kg)(?:体重)?(?:算算|算|换算)?[呢吗？?。 ]*"
)
NEXT_LOAD = re.compile(
    r"(?:那|下次|我|还能|能|可以|要不要|该|怎么|是否){0,4}(?:加重|加重量|加量|继续练|继续训练)[吗呢？?。 ]*"
)


def follow_up_type(text):
    question = normalize("NFKC", text).lower().strip()
    if PER_KG.fullmatch(question):
        return "per_kg"
    if NEXT_LOAD.fullmatch(question):
        return "load"
    if FOLLOW_UP.fullmatch(question):
        return "more"


def measurement_names(question):
    plain = re.sub("静息心率|心率变异性?", "", question)
    return tuple(
        name
        for name, terms in (
            ("心率", ("心率", "脉搏")),
            ("血氧饱和度", ("血氧", "spo2")),
            ("瘦体重", ("瘦体重",)),
            ("胸围", ("胸围",)),
            ("臀围", ("臀围",)),
            ("上臂围", ("上臂围",)),
            ("大腿围", ("大腿围",)),
        )
        if any(t in plain for t in terms)
    )


def choose(text, mode, today, *, previous=None, planning=False):
    question = normalize("NFKC", text).lower().strip()
    week = Window(today - timedelta(days=6), today)
    if planning:
        return Plan(("hypertrophy",), week)
    keys = [
        k
        for k, skill in SKILLS.items()
        if any(term in question for term in skill.terms)
    ]
    measurements = measurement_names(question)
    if measurements:
        keys.insert(0, "measurements")
        if (
            "weight" in keys
            and "瘦体重" in question
            and "体重" not in question.replace("瘦体重", "")
        ):
            keys.remove("weight")
    if "energy" not in keys and re.search(
        r"(?<![a-z])(?:bmr|ree|rmr)(?![a-z])", question
    ):
        keys.append("energy")
    if (
        "pace" in keys
        and "activity" in keys
        and not any(t in question for t in ("运动时长", "运动量", "有氧"))
    ):
        keys.remove("activity")
    if "effort" in keys and "hypertrophy" in keys:
        keys.remove("hypertrophy")
    if "plan_follow_up" in keys and "hypertrophy" in keys:
        keys.remove("hypertrophy")
    if (
        "sleep_variability" in keys
        and "recovery" in keys
        and not any(t in question for t in ("心率", "hrv", "rhr", "恢复"))
    ):
        keys.remove("recovery")
    baseline = []
    if "goal" in keys:
        for k in ("hypertrophy", "progression"):
            if k in keys and not any(
                n in question for n in (*LIFTS, "力量", "训练量", "负重")
            ):
                keys.remove(k)
    if "baseline" in keys:
        for item, measure in (("steps", "步数"), ("weight", "体重")):
            if item in keys:
                keys.remove(item)
                baseline.append(measure)
        if "recovery" in keys:
            keys.remove("recovery")
    protein = "蛋白" in question or "protein" in question
    if "protein_density" in keys and not protein:
        keys.remove("protein_density")
    if "weight" in keys and protein and "protein_density" not in keys:
        keys.append("protein_density")
    if "bmi" in keys and "体重指数" in question and "weight" in keys:
        keys.remove("weight")
    if mode == "weekly" or "周报" in question:
        extra = [k for k in keys if SKILLS[k].local]
        window = week if mode == "weekly" else period(question, today) or week
        return Plan(
            ("hypertrophy", "activity", "nutrition", "recovery", *extra),
            window,
            local=bool(extra)
            or window.start < week.start
            or window.compare_start is not None,
            measurements=measurements,
        )
    explicit_lift = any(
        name in question for name in (*LIFTS, "增肌", "力量", "负重", "组数")
    )
    if "activity" in keys and "progression" in keys and not explicit_lift:
        keys.remove("progression")
    if "hypertrophy" in keys:
        other_topic = "nutrition" in keys or "recovery" in keys
        incidental = (
            not explicit_lift
            and other_topic
            and not any(
                word in question
                for word in ("训练", "锻炼", "健身", "练了", "练什么", "练几", "怎么练")
            )
        )
        if (
            "progression" in keys
            or "exercise" in keys
            or incidental
            or (
                not explicit_lift
                and "nutrition" in keys
                and re.search(r"(?:训练|健身|锻炼)[前后].{0,4}吃", question)
            )
            or ("activity" in keys and not explicit_lift)
        ):
            keys.remove("hypertrophy")
        elif not explicit_lift and any(
            w in question
            for w in (
                "练了什么",
                "练了啥",
                "训练情况",
                "训练回顾",
                "训练总结",
                "训练记录",
            )
        ):
            keys[keys.index("hypertrophy")] = "overview"
    window = period(question, today)
    follow = False
    focus = ()
    if previous and (intent := follow_up_type(question)):
        if previous.get("skill") == "safety":
            return Plan(("safety",), week, local=True, follow_up=True)
        topics = [
            k for k in previous.get("skills", ()) if k in SKILLS and SKILLS[k].tools
        ]
        if (
            intent == "per_kg"
            and "nutrition" in topics
            and question not in ("体重", "体重呢")
        ):
            keys, follow = ["nutrition", "protein_density"], True
        elif intent == "load" and previous.get("focus"):
            keys, follow, focus = ["progression"], True, tuple(previous["focus"])
        elif (
            intent == "more"
            and topics
            and (not keys or (keys == ["exercise"] and previous.get("focus")))
        ):
            keys, follow, focus = topics, True, tuple(previous.get("focus") or ())
        if follow and not window and previous.get("start") and previous.get("end"):
            window = Window(
                date.fromisoformat(previous["start"]),
                date.fromisoformat(previous["end"]),
                date.fromisoformat(previous["comparison_start"])
                if previous.get("comparison_start")
                else None,
            )
    window = window or week
    local = (
        (window.start < week.start or window.compare_start is not None)
        and any(SKILLS[k].tools for k in keys)
    ) or any(SKILLS[k].local for k in keys)
    signals = tuple(
        name
        for name, terms in (
            ("睡眠时长", ("睡", "熬夜")),
            ("静息心率", ("静息心率", "rhr")),
            ("心率变异性", ("心率变异", "hrv")),
        )
        if any(term in question for term in terms)
    )
    nutrients = tuple(
        name
        for name, terms in (
            ("kcal", ("千卡", "热量", "kcal")),
            ("protein_g", ("蛋白", "protein")),
            ("carbs_g", ("碳水",)),
            ("fat_g", ("脂肪",)),
        )
        if any(term in question for term in terms)
    )
    if follow:
        signals = signals or tuple(previous.get("signals") or ())
        nutrients = nutrients or tuple(previous.get("nutrients") or ())
        measurements = measurements or tuple(previous.get("measurements") or ())
    if "baseline" in keys:
        if follow:
            baseline = list(previous.get("baseline_measures") or ())
        else:
            baseline.extend(signals)
    comparison_fields = ()
    lag = 0
    if follow and "day_comparison" in keys:
        comparison_fields = tuple(previous.get("comparison_fields") or ())
        lag = previous.get("lag_days") or 0
    elif re.search(
        "训练日|运动日|练和不练|有训练记录|训练后(?:第二天|次日)|(?:运动|训练).*(?:关系|相关|影响|导致)",
        question,
    ) and ("睡眠时长" in signals or "nutrition" in keys):
        fields = ["睡眠时长"] if "睡眠时长" in signals else []
        if "nutrition" in keys:
            fields.extend(nutrients or ("kcal", "protein_g", "fat_g", "carbs_g"))
        lag = int(bool(re.search("次日|第二天|隔天", question)))
        comparison_fields = tuple(fields)
        keys = ["day_comparison"] + [
            k
            for k in keys
            if k not in ("recovery", "hypertrophy", "nutrition", "activity")
        ]
        local = True
    plan = Plan(
        tuple(keys or ["general"]),
        window,
        local,
        follow,
        focus,
        signals,
        nutrients,
        baseline_measures=tuple(baseline),
        measurements=measurements,
        comparison_fields=comparison_fields,
        lag_days=lag,
    )
    if re.search(
        r"公式|文献|科学依据|研究依据|依据是|出处|引用来源|怎么计算|怎么算的|pmid|doi\b",
        question,
    ):
        return Plan(
            ("evidence",),
            week,
            local=True,
            evidence_for=plan.tools,
            measurements=measurements,
            signals=signals,
            baseline_measures=plan.baseline_measures,
            comparison_fields=plan.comparison_fields,
        )
    return plan
