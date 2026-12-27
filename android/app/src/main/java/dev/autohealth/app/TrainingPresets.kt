package dev.autohealth.app

import java.time.LocalDate
import org.json.JSONObject

// Search terms are hints only. Never merge history by alias or infer an implement from "卧推".
internal val exerciseCatalog = linkedMapOf(
    "胸与推举" to linkedMapOf(
        "杠铃卧推" to "平板卧推 胸推 barbell bench press",
        "哑铃卧推" to "平板卧推 dumbbell bench press",
        "上斜哑铃卧推" to "上胸 incline dumbbell bench press",
        "上斜杠铃卧推" to "上胸 incline barbell bench press",
        "俯卧撑" to "自重 掌上压 push up",
        "器械推胸" to "坐姿推胸 固定器械 chest press",
        "绳索夹胸" to "龙门架 飞鸟 cable fly",
        "哑铃飞鸟" to "夹胸 dumbbell fly"
    ),
    "背与拉力" to linkedMapOf(
        "坐姿划船" to "器械 绳索 seated row",
        "哑铃划船" to "单臂划船 dumbbell row",
        "杠铃划船" to "俯身划船 barbell row",
        "高位下拉" to "背阔肌 lat pulldown",
        "引体向上" to "自重 单杠 pull up",
        "反手引体向上" to "自重 单杠 chin up",
        "直臂下拉" to "绳索 背阔肌 straight arm pulldown",
        "背屈伸" to "山羊挺身 罗马椅 back extension"
    ),
    "腿与臀" to linkedMapOf(
        "杠铃深蹲" to "后蹲 back squat",
        "高脚杯深蹲" to "哑铃 壶铃 goblet squat",
        "徒手深蹲" to "自重 bodyweight squat",
        "硬拉" to "传统硬拉 deadlift",
        "罗马尼亚硬拉" to "后链 RDL romanian deadlift",
        "腿举" to "倒蹬机 leg press",
        "臀推" to "髋推 hip thrust",
        "弓步蹲" to "箭步蹲 lunge",
        "保加利亚分腿蹲" to "单腿蹲 bulgarian split squat",
        "腿弯举" to "腘绳肌 leg curl",
        "腿屈伸" to "腿伸展 股四头肌 leg extension",
        "提踵" to "小腿 calf raise"
    ),
    "肩与手臂" to linkedMapOf(
        "哑铃肩推" to "推肩 哑铃推举 dumbbell shoulder press",
        "杠铃肩推" to "推肩 杠铃推举 OHP overhead press",
        "侧平举" to "三角肌中束 lateral raise",
        "前平举" to "三角肌前束 front raise",
        "反向飞鸟" to "三角肌后束 reverse fly",
        "绳索面拉" to "后束 face pull",
        "哑铃弯举" to "二头肌 dumbbell curl",
        "杠铃弯举" to "二头肌 barbell curl",
        "绳索下压" to "三头肌 cable pushdown",
        "双杠臂屈伸" to "自重 三头肌 dips"
    ),
    "核心" to linkedMapOf(
        "卷腹" to "腹肌 crunch",
        "死虫" to "腹肌 dead bug",
        "悬垂举腿" to "腹肌 单杠 hanging leg raise",
        "仰卧起坐" to "腹肌 sit up",
        "俄罗斯转体" to "腹斜肌 russian twist",
        "健腹轮" to "腹肌 滚轮 ab wheel"
    ),
    "有氧" to linkedMapOf(
        "跑步" to "户外 慢跑 running",
        "快走" to "健走 brisk walk",
        "骑行" to "单车 自行车 cycling",
        "椭圆机" to "elliptical",
        "游泳" to "swimming",
        "步行" to "散步 walking",
        "跑步机" to "室内跑 treadmill",
        "动感单车" to "室内骑行 固定自行车 spinning",
        "划船机" to "测功仪 rowing machine",
        "跳绳" to "跳跃 jump rope",
        "爬楼梯" to "登阶机 stair climbing",
        "徒步" to "登山 爬山 hiking"
    )
)

private val categories = exerciseCatalog.flatMap { (category, names) ->
    names.keys.map { it to category }
}.toMap()

private val bodyParts = mapOf(
    "胸与推举" to "胸部 胸肌", "背与拉力" to "背部 背肌", "腿与臀" to "腿部 臀部 下肢",
    "肩与手臂" to "肩部 手臂 上肢", "核心" to "腹部 腹肌"
)

private val whitespace = Regex("[\\s_-]+")
private fun String.searchKey() = lowercase().replace(whitespace, "")

internal fun matchesExercise(name: String, query: String): Boolean {
    val key = query.searchKey()
    val category = categories[name].orEmpty()
    return name.searchKey().contains(key) || category.contains(key) || bodyParts[category]?.contains(key) == true ||
        exerciseCatalog[category]?.get(name)?.searchKey()?.contains(key) == true
}

internal class TrainingIndex(entries: List<Entry>) {
    private val byName = entries.filter { it.kind == Kind.Training }
        .sortedWith(healthMeasurementOrder).groupBy { it.name }
    val recent = byName.keys.take(8)
    val frequent = byName.keys.filter { byName.getValue(it).size >= 2 }
        .sortedByDescending { byName.getValue(it).size }.take(8)
    val names get() = byName.keys

    fun groups(choices: List<String>, planned: List<String> = emptyList()): Map<String, List<String>> {
        val allowed = choices.toSet()
        val groups = linkedMapOf(
            "已采纳计划" to planned.distinct().filter { it in allowed },
            "最近" to recent.filter { it in allowed },
            "常用" to frequent.filter { it in allowed }
        )
        groups.putAll(allowed.groupBy { categories[it] ?: "其他动作" })
        return groups.filterValues { it.isNotEmpty() }
    }

    fun previous(name: String, cardio: Boolean, day: LocalDate) =
        byName[name]?.firstOrNull { it.isCardio == cardio && it.date <= day }
    fun shortcuts(day: LocalDate): List<TrainingTemplate> =
        names.mapNotNull { previous(it, isCardio(it), day) }
            .sortedWith(healthMeasurementOrder).take(3).map { it.asTemplate() }
    fun isCardio(name: String) = when (val category = categories[name]) {
        null -> byName[name]?.firstOrNull()?.isCardio == true
        else -> category == "有氧"
    }
    fun history(name: String) = byName[name].orEmpty()
}

internal data class TrainingTemplate(
    val name: String,
    val label: String,
    val amount: Double? = null,
    val sets: Int? = null,
    val reps: Int? = null,
    val rows: List<SetDetail> = emptyList(),
    val duration: Double? = null,
    val distance: Double? = null,
) {
    val summary: String get() = when {
        duration != null -> "${fmt(duration)} 分钟" + (distance?.let { " · ${fmt(it)} km" } ?: "")
        rows.isNotEmpty() -> {
            val minimum = rows.minOf { it.weight }
            val maximum = rows.maxOf { it.weight }
            val weight = if (minimum == maximum) fmt(minimum) else "${fmt(minimum)}–${fmt(maximum)}"
            val reps = if (rows.all { it.reps == rows.first().reps }) "× ${rows.first().reps} 次"
                else "· 共 ${rows.sumOf { it.reps }} 次"
            "$weight kg · ${rows.size} 组 $reps"
        }
        else -> (amount?.let { "${fmt(it)} kg" } ?: "负重待补") + " · $sets 组 × $reps 次"
    }
}

internal fun Entry.asTemplate(): TrainingTemplate {
    val label = "上次 · $date"
    return when {
        isCardio -> TrainingTemplate(name, label, duration = duration, distance = distance)
        setDetails.isNotEmpty() -> TrainingTemplate(name, label, rows = setDetails.map { it.copy(rpe = null) })
        else -> TrainingTemplate(name, label, amount, sets, reps)
    }
}

private fun JSONObject.count(name: String, maximum: Int) =
    optDouble(name).takeIf { it in 1.0..maximum.toDouble() && it % 1 == 0.0 }?.toInt()

internal fun activeMoves(records: List<StoredRecord>): List<TrainingTemplate> = buildList {
    for (record in records) {
        if (record.kind != "plan" || record.deleted || record.rejected || record.remoteData != null) continue
        val data = runCatching { JSONObject(record.data) }.getOrNull() ?: continue
        if (data.optString("status") != "active") continue
        val moves = data.optJSONArray("exercises") ?: continue
        for (i in 0 until moves.length()) {
            val move = moves.optJSONObject(i) ?: continue
            val name = (move.opt("name") as? String)?.trim() ?: continue
            val sets = move.count("sets", 500) ?: continue
            val reps = move.count("reps", 10000) ?: continue
            val kg = if (move.isNull("weight")) null else move.optDouble("weight")
            if (name.length !in 1..200 || (kg != null && kg !in 0.0..1e9)) continue
            add(TrainingTemplate(name, "计划 · " + data.optString("title"), kg, sets, reps))
        }
    }
}.distinct()

// An imported watch session can span many segments. Offer the session once, never each set.
internal fun sessionsOn(entries: List<Entry>, day: LocalDate): Map<String, String> {
    val sessions = entries.filter { it.kind == Kind.Training && it.date == day && !it.sessionId.isNullOrBlank() }
        .groupBy { requireNotNull(it.sessionId) }
    return sessions.entries.mapIndexed { i, (id, rows) ->
        val first = rows.filter { it.measuredTime != null }.minByOrNull { requireNotNull(it.measuredTime) } ?: rows.first()
        val time = first.measuredTime?.let { "${it.format(measurementTimeFormat)} " }.orEmpty()
        val number = if (sessions.size > 1) "${i + 1} · " else ""
        val count = if (rows.size > 1) "等 ${rows.size} 条" else ""
        id to "$number$time${first.name}$count"
    }.toMap()
}
