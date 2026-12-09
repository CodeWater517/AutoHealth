package dev.autohealth.app

import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.format.ResolverStyle
import java.util.Locale
import java.util.UUID

enum class Kind(val label: String) { Health("健康"), Training("训练"), Food("饮食") }

data class SetDetail(val weight: Double, val reps: Int, val rpe: Double? = null)

data class Entry(
    val id: String = UUID.randomUUID().toString(),
    val kind: Kind,
    val name: String,
    val date: LocalDate,
    val amount: Double? = null,
    val measure: String = "体重",
    val meal: String = "",
    val sets: Int? = null,
    val reps: Int? = null,
    val duration: Double? = null,
    val distance: Double? = null,
    val burn: Double? = null,
    val rpe: Double? = null,
    val protein: Double? = null,
    val carbs: Double? = null,
    val fat: Double? = null,
    val notes: String = "",
    val source: String = "手动记录",
    val measuredTime: LocalTime? = null,
    val timezone: String = java.util.TimeZone.getDefault().id,
    val setDetails: List<SetDetail> = emptyList(),
    val sessionId: String? = null
)

val measurementTimeFormat: DateTimeFormatter =
    DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT).withResolverStyle(ResolverStyle.STRICT)

fun parseMeasurementTime(input: String): LocalTime? = try {
    LocalTime.parse(input.trim(), measurementTimeFormat)
} catch (_: DateTimeParseException) {
    null
}

val healthMeasurementOrder: Comparator<Entry> =
    compareByDescending<Entry> { it.date }.thenByDescending { it.measuredTime }.thenByDescending { it.id }

val Entry.measurementLabel: String
    get() = measuredTime?.let { "$date ${it.format(measurementTimeFormat)}" } ?: "$date（仅日期）"

val exercises: Map<String, List<String>> = linkedMapOf(
    "胸与推举" to listOf("杠铃卧推", "哑铃卧推", "上斜哑铃卧推", "俯卧撑"),
    "背与拉力" to listOf("坐姿划船", "哑铃划船", "杠铃划船", "高位下拉", "引体向上"),
    "腿与臀" to listOf("杠铃深蹲", "高脚杯深蹲", "罗马尼亚硬拉", "腿举", "臀推", "弓步蹲"),
    "肩与手臂" to listOf("哑铃肩推", "侧平举", "哑铃弯举", "绳索下压"),
    "核心" to listOf("卷腹", "死虫", "悬垂举腿"),
    "有氧" to listOf("跑步", "快走", "骑行", "椭圆机", "游泳")
)
val measures: Map<String, String> = linkedMapOf(
    "体重" to "kg", "体脂率" to "%", "腰围" to "cm", "胸围" to "cm", "臀围" to "cm",
    "上臂围" to "cm", "大腿围" to "cm", "瘦体重" to "kg", "步数" to "步", "睡眠时长" to "小时",
    "心率" to "次/分", "静息心率" to "次/分", "血氧饱和度" to "%", "心率变异性" to "ms"
)

val Entry.isCardio: Boolean
    get() = kind == Kind.Training && duration != null && sets == null && setDetails.isEmpty()

fun fmt(n: Double): String = if (n.isFinite()) BigDecimal.valueOf(n).stripTrailingZeros().toPlainString() else "—"

val Entry.valueLabel: String
    get() {
        val value = amount?.let(::fmt) ?: "—"
        return when {
            isCardio -> "${fmt(requireNotNull(duration))} 分钟" + (distance?.let { " · ${fmt(it)} km" } ?: "")
            setDetails.isNotEmpty() -> "${setDetails.size} 组 · ${setDetails.sumOf { it.reps }} 次"
            kind == Kind.Training -> "$value kg · ${sets ?: "—"} 组 × ${reps ?: "—"} 次"
            kind == Kind.Health -> "$value ${measures[measure] ?: "kg"}"
            else -> amount?.let { "$value kcal" } ?: "热量待补"
        }
    }

val Kind.wireName: String
    get() = when (this) {
        Kind.Health -> "health"
        Kind.Training -> "workout"
        Kind.Food -> "nutrition"
    }

private fun JSONObject.number(key: String) = optDouble(key, Double.NaN).takeIf { it.isFinite() }

fun readEntry(id: String, wireName: String, row: JSONObject): Entry {
    val kind = Kind.entries.first { it.wireName == wireName }
    val date = LocalDate.parse(row.getString("date"))
    val measuredTime = parseMeasurementTime(row.optString("measuredTime"))
    val details = row.optJSONArray("setDetails") ?: JSONArray()
    return Entry(id = id, kind = kind, date = date, measuredTime = measuredTime, name = row.getString("name"),
        timezone = row.getString("timezone"),
        sessionId = if (row.isNull("sessionId")) null else row.getString("sessionId"),
        setDetails = List(details.length()) { i ->
            val item = details.getJSONObject(i)
            SetDetail(item.getDouble("weight"), item.getInt("reps"), item.number("rpe"))
        },
        amount = row.number("amount"), measure = row.optString("measure", "体重"), meal = row.optString("meal", ""),
        sets = row.number("sets")?.toInt(), reps = row.number("reps")?.toInt(), duration = row.number("duration"),
        distance = row.number("distance"), burn = row.number("burn"), rpe = row.number("rpe"),
        protein = row.number("protein"), carbs = row.number("carbs"), fat = row.number("fat"),
        notes = row.optString("notes", ""), source = row.optString("source", "手动记录"))
}

private fun wireTimezone(id: String): String {
    val offset = Regex("GMT([+-])(0[0-9]|1[0-4]):00").matchEntire(id) ?: return id
    val hours = offset.groupValues[2].toInt()
    if (hours == 0) return "Etc/UTC"
    return "Etc/GMT" + (if (offset.groupValues[1] == "+") "-" else "+") + hours
}

fun Entry.toData(): JSONObject = JSONObject()
    .put("date", date.toString()).put("timezone", wireTimezone(timezone))
    .put("name", name).put("amount", amount)
    .put("notes", notes).put("source", source)
    .put("measuredTime", measuredTime?.format(measurementTimeFormat))
    .apply {
        when (kind) {
            Kind.Health -> put("measure", measure)
            Kind.Food -> put("meal", meal).put("protein", protein).put("carbs", carbs).put("fat", fat)
            Kind.Training -> {
                put("sets", sets).put("reps", reps).put("duration", duration).put("distance", distance)
                    .put("burn", burn).put("rpe", rpe).put("sessionId", sessionId)
                if (setDetails.isNotEmpty()) put("setDetails", JSONArray().apply {
                    setDetails.forEach { put(JSONObject().put("weight", it.weight).put("reps", it.reps).put("rpe", it.rpe)) }
                })
            }
        }
    }
