package dev.autohealth.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.mapSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.YearMonth
import java.util.UUID
import org.json.JSONObject

private val mealOptions = listOf("", "早餐", "午餐", "晚餐", "加餐")
private val macroLabels = mapOf("protein" to "蛋白质", "carbs" to "碳水化合物", "fat" to "脂肪")

private fun Double?.editable() = this?.takeIf { it.isFinite() }?.let(::fmt).orEmpty()

internal class RecordDraft(values: Map<String, String>) {
    val fields = mutableStateMapOf<String, String>().apply { putAll(values) }
    operator fun get(field: String) = fields[field].orEmpty()
    fun update(field: String, text: String) { fields[field] = text }
    fun number(field: String) = this[field].trim().toDoubleOrNull()?.takeIf { it.isFinite() }

    fun entry(kind: Kind, cardio: Boolean, initial: Entry?): Entry {
        val result = Entry(id = this["id"], kind = kind,
            name = if (kind == Kind.Health) this["measure"] else this["name"].trim(),
            date = LocalDate.parse(this["date"]), notes = this["notes"].trim(),
            timezone = initial?.timezone ?: java.time.ZoneId.systemDefault().id,
            source = initial?.source ?: "手动记录",
            measuredTime = initial?.measuredTime,
            sessionId = this["sessionId"].takeIf { kind == Kind.Training && it.isNotBlank() })
        return when (kind) {
            Kind.Health -> result.copy(name = initial?.takeIf { it.measure == this["measure"] }?.name ?: this["measure"],
                measure = this["measure"], amount = number("amount"), measuredTime = parseMeasurementTime(this["measuredTime"]),
                source = initial?.source?.ifBlank { "手动记录" } ?: "手动记录")
            Kind.Food -> result.copy(foodDetail = currentFoodDetail(), meal = this["meal"], amount = number("amount"), source = foodSource(),
                protein = number("protein"), carbs = number("carbs"), fat = number("fat"))
            Kind.Training -> if (cardio) {
                val imported = initial?.takeIf { it.isCardio && it.name == result.name }
                result.copy(duration = number("duration"), distance = number("distance"), burn = number("burn"),
                    amount = imported?.amount, rpe = imported?.rpe)
            } else {
                if (this["variable"] == "true") {
                    val rows = completedSets()
                    require(rows.isNotEmpty())
                    val imported = initial?.takeIf { it.setDetails == rows && it.name == result.name }
                    return result.copy(setDetails = rows, sets = if (imported == null) rows.size else imported.sets,
                        duration = number("duration"), burn = number("burn"),
                        distance = initial?.takeIf { !it.isCardio && it.name == result.name }?.distance,
                        amount = imported?.amount, reps = imported?.reps, rpe = imported?.rpe)
                }
                result.copy(amount = number("amount"), sets = number("sets")?.toInt(),
                    distance = initial?.takeIf { !it.isCardio && it.name == result.name }?.distance,
                    reps = number("reps")?.toInt(), rpe = number("rpe"), duration = number("duration"), burn = number("burn"))
            }
        }
    }

    companion object {
        val saver = mapSaver(save = { it: RecordDraft -> it.fields.toMap() },
            restore = { saved -> RecordDraft(saved.mapValues { it.value as String }) })

        fun from(entry: Entry?, date: LocalDate, newTraining: Boolean = false) = RecordDraft(mapOf(
            "variable" to (!entry?.setDetails.isNullOrEmpty()).toString(),
            "cardio" to (entry?.isCardio == true).toString(),
            "completed" to (if (newTraining) "0" else "1").repeat(entry?.setDetails.orEmpty().size),
            "details" to entry?.setDetails.orEmpty().setText(),
            "sessionId" to if (entry == null || newTraining) UUID.randomUUID().toString() else entry.sessionId.orEmpty(),
            "id" to (entry?.id ?: UUID.randomUUID().toString()), "name" to entry?.name.orEmpty(),
            "date" to (entry?.date ?: date).toString(), "notes" to entry?.notes.orEmpty(),
            "measuredTime" to entry?.measuredTime?.format(measurementTimeFormat).orEmpty(),
            "meal" to entry?.meal.orEmpty(), "measure" to (entry?.measure ?: "体重"),
            "foodSource" to entry?.source.orEmpty(), "foodDetail" to entry?.foodDetail.orEmpty(),
            "amount" to entry?.amount.editable(),
            "sets" to entry?.takeIf { it.setDetails.isEmpty() }?.sets?.toString().orEmpty(),
            "reps" to entry?.reps?.toString().orEmpty(), "rpe" to entry?.rpe.editable(),
            "burn" to entry?.burn.editable(), "duration" to entry?.duration.editable(),
            "distance" to entry?.distance.editable(), "protein" to entry?.protein.editable(),
            "carbs" to entry?.carbs.editable(), "fat" to entry?.fat.editable()
        ))
    }
}

private data class NumericField(
    val key: String, val label: String, val optional: Boolean = false,
    val minimum: Double = 0.0, val maximum: Double? = null, val step: Double? = null
) {
    fun problem(draft: RecordDraft): String? {
        if (optional && draft[key].isBlank()) return null
        val value = draft.number(key) ?: return "请填写${label.substringBefore('（')}"
        if (value > 1e9 || (key == "duration" && value > 1e6)) return "数值过大"
        if (value < minimum) return "${label.substringBefore('（')}不能小于 ${fmt(minimum)}"
        if (maximum != null && value > maximum) return "${label.substringBefore('（')}不能超过 ${fmt(maximum)}"
        if (step != null && value % step != 0.0) return if (step == 1.0) "${label.substringBefore('（')}请填写整数" else "RPE 请按 0.5 递增填写"
        return null
    }
}

private fun numericFields(kind: Kind, measure: String, cardio: Boolean): List<NumericField> {
    val burn = NumericField("burn", "本动作消耗（kcal，可选）", optional = true)
    return when (kind) {
        Kind.Health -> listOf(NumericField("amount", "测量值（${measures[measure].orEmpty()}）",
            maximum = when {
                measures[measure] == "%" -> 100.0
                measure == "睡眠时长" -> 24.0
                else -> null
            }, step = if (measure == "步数") 1.0 else null))
        Kind.Food -> listOf(NumericField("amount", "热量（kcal，可选）", optional = true)) + macroLabels.map { (key, label) ->
            NumericField(key, "${label}（g，可选）", optional = true)
        }
        Kind.Training -> if (cardio) listOf(
            NumericField("duration", "时长（分钟）", minimum = 0.1),
            NumericField("distance", "距离（km，可选）", optional = true), burn
        ) else listOf(
            NumericField("amount", "负重（kg，未知留空，自重填 0）", optional = true),
            NumericField("sets", "组数", minimum = 1.0, maximum = 500.0, step = 1.0),
            NumericField("reps", "每组次数", minimum = 1.0, maximum = 10000.0, step = 1.0),
            NumericField("rpe", "主观用力程度（RPE，0–10，可选）", optional = true, maximum = 10.0, step = 0.5),
            NumericField("duration", "本动作时长（分钟，可选）", optional = true, minimum = 0.1), burn
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun RecordEditor(
    kind: Kind, initial: Entry?, defaultDate: LocalDate, entries: List<Entry>,
    onBack: () -> Unit, onDelete: (() -> Unit)?, onSave: (Entry) -> Unit
) {
    // A coach/photo suggestion has initial values, but is not a previously completed workout.
    val newTraining = rememberSaveable(kind, initial?.id) {
        kind == Kind.Training && (initial == null || entries.none { it.id == initial.id })
    }
    val draft = rememberSaveable(kind, initial?.id, saver = RecordDraft.saver) {
        RecordDraft.from(initial, defaultDate, newTraining)
    }
    var preview by rememberSaveable(kind, initial?.id) { mutableStateOf(false) }
    var showMacros by rememberSaveable(kind, initial?.id) {
        mutableStateOf(kind == Kind.Food && macroLabels.keys.any { draft[it].isNotBlank() })
    }
    var picker by rememberSaveable { mutableStateOf("") }
    var submitted by rememberSaveable { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val back = { if (preview) preview = false else onBack() }
    BackHandler(enabled = preview && picker.isEmpty()) { preview = false }
    val cardio = kind == Kind.Training && draft["cardio"] == "true"
    val variable = kind == Kind.Training && !cardio && draft["variable"] == "true"
    val pairTrainingFields = kind == Kind.Training &&
        LocalConfiguration.current.screenWidthDp >= 360 * LocalDensity.current.fontScale
    val fields = numericFields(kind, draft["measure"], cardio).filterNot {
        variable && it.key in listOf("sets", "reps", "rpe", "amount")
    }.map { field ->
        // Imported values may be more precise than the manual half-step input.
        if (field.key == "rpe" && initial?.rpe != null && draft.number("rpe") == initial.rpe)
            field.copy(step = null) else field
    }
    val date = LocalDate.parse(draft["date"])
    val invalidTime = kind == Kind.Health && draft["measuredTime"].isNotBlank() &&
        parseMeasurementTime(draft["measuredTime"]) == null
    val issue = when {
        kind == Kind.Training && draft["name"].isBlank() -> "请选择动作"
        kind == Kind.Food && draft["name"].isBlank() -> "请输入餐食名称"
        kind == Kind.Food && draft["name"].trim().length > MAX_MEAL_NAME -> "餐食名称最多 200 字"
        date.isAfter(LocalDate.now()) -> "请选择今天或之前的日期"
        variable && draft.completedSets().isEmpty() -> "请至少勾选一组已完成的训练"
        kind == Kind.Health && draft["measure"] in setOf("体重","腰围","胸围","臀围","上臂围","大腿围","瘦体重","静息心率","心率") && draft.number("amount") == 0.0 -> "测量值必须大于 0"
        invalidTime -> "请按 24 小时制填写测量时间，例如 08:30"
        else -> fields.firstNotNullOfOrNull { it.problem(draft) }
    }

    val top = remember { BringIntoViewRequester() }
    var scrollToTop by remember { mutableStateOf(false) }
    LaunchedEffect(preview) {
        if (scrollToTop) { top.bringIntoView(); scrollToTop = false }
    }
    TextButton(onClick = { scrollToTop = preview; back() }, modifier = Modifier.bringIntoViewRequester(top)) {
        Text(if (preview) "‹ 返回修改" else "‹ 返回")
    }
    if (preview) {
        val record = draft.entry(kind, cardio, initial)
        Heading("核对${kind.label}记录")
        if (variable && record.setDetails.size < draft["completed"].length) {
            Text("只保存已勾选的 ${record.setDetails.size} 组，其余 ${draft["completed"].length - record.setDetails.size} 组将忽略。", color = Muted)
        }
        Panel(tinted = true) { EntryDetail(record) }
        Primary("确认保存") { onSave(record) }
        return
    }
    Heading(if (kind == Kind.Training) "填写训练卡" else "记录${kind.label}")
    Column(verticalArrangement = Arrangement.spacedBy(13.dp)) {
        when (kind) {
            Kind.Training -> TrainingChoice(draft, entries, date, newTraining, picker == "move",
                open = { focus.clearFocus(); picker = "move" },
                close = { picker = "" }, changed = { submitted = false })
            Kind.Health -> OptionField("测量指标", draft["measure"], measures.keys.toList()) { metric ->
                if (metric != draft["measure"]) {
                    draft.update("measure", metric)
                    draft.update("amount", "")
                }
            }
            Kind.Food -> {
                FoodShortcuts(draft, entries) {
                    submitted = false
                    showMacros = false
                }
                DraftTextField("餐食名称", draft["name"], { draft.update("name", it) },
                    invalid = submitted && (draft["name"].isBlank() || draft["name"].trim().length > MAX_MEAL_NAME),
                    maxLines = 3)
                OptionField("餐次（可选）", draft["meal"], mealOptions) { draft.update("meal", it) }
            }
        }
        if (kind != Kind.Training || draft["name"].isNotBlank()) {
            if (kind == Kind.Training && !cardio) {
                TrainingSets(draft, variable)
            }
            fields.forEachIndexed { index, field ->
                when (field.key) {
                    "sets", "duration", "distance" -> {
                        val next = fields.getOrNull(index + 1)
                        if (pairTrainingFields && next != null && next.key in listOf("burn", "reps")) {
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                listOf(field, next).forEach { item ->
                                    val short = item.copy(label = item.label.removePrefix("本动作"))
                                    NumberField(draft, short, submitted, Modifier.weight(1f))
                                }
                            }
                        } else {
                            NumberField(draft, field, submitted)
                        }
                    }
                    "reps", "burn" -> if (!pairTrainingFields) NumberField(draft, field, submitted)
                    "protein", "carbs", "fat" -> {
                        if (field.key == "protein") {
                            FoodMacroToggle(draft, showMacros) { showMacros = !showMacros }
                        }
                        if (showMacros) NumberField(draft, field, submitted)
                    }
                    else -> NumberField(draft, field, submitted)
                }
            }
        }
        PickerTrigger("记录日期", draft["date"], true) { focus.clearFocus(); picker = "day" }
        if (newTraining && draft["name"].isNotBlank()) TrainingSessionField(draft, entries, date)
        if (kind == Kind.Health) {
            DraftTextField("测量时间（HH:mm，可选）", draft["measuredTime"],
                { draft.update("measuredTime", it) }, invalid = submitted && invalidTime)
        }
        DraftTextField("备注（可选）", draft["notes"], { draft.update("notes", it.take(240)) })
        if (submitted && issue != null) Text(issue, color = MaterialTheme.colorScheme.error, fontSize = 14.sp)
        Primary("预览记录") {
            focus.clearFocus()
            submitted = true
            if (issue == null) { scrollToTop = true; preview = true }
            else if (kind == Kind.Training && draft["name"].isBlank()) picker = "move"
            else if (kind == Kind.Food && fields.any { it.key in macroLabels && it.problem(draft) != null }) showMacros = true
        }
    }

    if (initial != null && onDelete != null) TextButton(onClick = onDelete) { Text("删除记录", color = MaterialTheme.colorScheme.error) }
    if (picker == "day") {
        CalendarSheet(date, entries.filter { it.kind == kind }.mapTo(mutableSetOf()) { it.date },
            title = if (kind == Kind.Training) "训练日历" else "记录日期",
            marker = if (kind == Kind.Training) "有训练记录" else "有${kind.label}记录",
            onPick = { if (it != date && kind == Kind.Training) draft.update("sessionId", UUID.randomUUID().toString()); draft.update("date", it.toString()); picker = "" }, onClose = { picker = "" })
    }
}

@Composable
private fun NumberField(draft: RecordDraft, field: NumericField, submitted: Boolean, modifier: Modifier = Modifier) {
    DraftTextField(field.label, draft[field.key], { draft.update(field.key, it) }, modifier,
        if (field.step == 1.0) KeyboardType.Number else KeyboardType.Decimal,
        invalid = submitted && field.problem(draft) != null)
}

@Composable
internal fun DraftTextField(label: String, value: String, onChange: (String) -> Unit,
    modifier: Modifier = Modifier, keyboard: KeyboardType = KeyboardType.Text, invalid: Boolean = false,
    maxLines: Int = 1) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, color = Ink, fontSize = 14.sp, fontWeight = FontWeight.Medium)
        OutlinedTextField(value = value, onValueChange = onChange,
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = label }, singleLine = maxLines == 1, maxLines = maxLines,
            isError = invalid, shape = RoundedCornerShape(12.dp),
            colors = OutlinedTextFieldDefaults.colors(unfocusedBorderColor = Rule, unfocusedContainerColor = Color.White,
                focusedContainerColor = Color.White), keyboardOptions = KeyboardOptions(keyboardType = keyboard))
    }
}

@Composable
internal fun OptionField(label: String, selected: String, options: List<String>, onChange: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, color = Ink, fontSize = 14.sp, fontWeight = FontWeight.Medium)
        Box {
            Surface(onClick = { expanded = true }, color = Color.White, shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, Rule), modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(selected.ifBlank { "未选择" }, color = Ink, modifier = Modifier.weight(1f))
                    Icon(Icons.Default.ArrowDropDown, "选择${label}", tint = Muted)
                }
            }
            DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
                options.forEach { option ->
                    DropdownMenuItem(text = { Text(option.ifBlank { "未选择" }) }, onClick = { onChange(option); expanded = false })
                }
            }
        }
    }
}

@Composable
fun PickerTrigger(label: String, value: String, isCalendar: Boolean, onClick: () -> Unit) {
    Surface(onClick = onClick, color = Color.White, border = BorderStroke(1.dp, Rule),
        shape = RoundedCornerShape(15.dp), modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(11.dp), horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(38.dp).background(Wash, RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
                Canvas(Modifier.size(22.dp)) {
                    val s = size.minDimension / 24
                    fun line(x: Int, y: Int, toX: Int, toY: Int) =
                        drawLine(Ink, Offset(x*s, y*s), Offset(toX*s, toY*s), strokeWidth = 1.7f*s)
                    if (isCalendar) {
                        drawRect(Ink, Offset(4*s, 6*s), Size(16*s, 14*s), style = Stroke(1.7f*s))
                        line(4, 10, 20, 10); line(8, 4, 8, 8); line(16, 4, 16, 8)
                    } else {
                        line(7, 8, 7, 16); line(4, 10, 4, 14); line(17, 8, 17, 16)
                        line(20, 10, 20, 14); line(7, 12, 17, 12)
                    }
                }
            }
            Column(Modifier.weight(1f)) {
                Text(label, color = Muted, fontSize = 12.sp)
                Text(value, color = Ink, fontWeight = FontWeight.SemiBold)
            }
            Icon(Icons.Default.ArrowDropDown, null, tint = Muted)
        }
    }
}

private fun Double?.withUnit(unit: String) = this?.takeIf { it.isFinite() }?.let { "${fmt(it)} $unit" } ?: "未记录"

@Composable
fun EntryDetail(entry: Entry, showDate: Boolean = true) {
    val pairs = buildList {
        if (entry.kind == Kind.Health) add("测量时间" to entry.measurementLabel)
        else if (showDate) add("日期" to entry.date.toString())
        when (entry.kind) {
            Kind.Training -> {
                add("动作" to entry.name)
                if (entry.source != "手动记录" && entry.source.isNotBlank()) add("来源" to entry.source)
                add("记录消耗" to entry.burn.withUnit("kcal"))
                add("时长" to entry.duration.withUnit("分钟"))
                if (entry.isCardio) {
                    if (entry.distance != null) add("距离" to entry.distance.withUnit("km"))
                } else {
                    if (entry.setDetails.isNotEmpty()) {
                        entry.setDetails.forEachIndexed { i, set ->
                            add("第 ${i + 1} 组" to ("${fmt(set.weight)} kg × ${set.reps} 次" +
                                (set.rpe?.let { " · RPE ${fmt(it)}" } ?: "")))
                        }
                        add("总训练量" to entry.volume.withUnit("kg"))
                    } else {
                        add("负重" to (entry.amount?.withUnit("kg") ?: "待补"))
                        add("组数" to entry.sets?.let { "$it 组" }.orEmpty().ifBlank { "未记录" })
                        add("每组次数" to entry.reps?.let { "$it 次" }.orEmpty().ifBlank { "未记录" })
                        add("总训练量" to entry.volume.withUnit("kg"))
                        if (entry.rpe != null) add("主观用力程度" to "${fmt(entry.rpe)} / 10")
                    }
                }
            }
            Kind.Health -> {
                add("指标" to entry.measure)
                add("测量值" to entry.valueLabel)
                add("来源" to entry.source.ifBlank { "手动记录" })
            }
            Kind.Food -> {
                add("餐次" to entry.meal.ifBlank { "未记录" })
                add("餐食" to entry.name)
                if (entry.source.isNotBlank() && entry.source != "手动记录") add("来源" to entry.source)
                val detail = entry.foodDetail?.let { JSONObject(it) }
                val ranges = detail?.takeUnless { it.optBoolean("manualTotals") }?.optJSONObject("ranges")
                if (detail != null) add("餐食明细" to detail.detailStatus())
                if (ranges != null) {
                    add("热量" to "${ranges.getJSONArray("amount").span()} kcal")
                    macroLabels.forEach { (key, label) -> add(label to "${ranges.getJSONArray(key).span()} g") }
                    add("统计参考" to entry.valueLabel)
                } else {
                    add("热量" to entry.valueLabel)
                    entry.protein?.let { add("蛋白质" to it.withUnit("g")) }
                    entry.carbs?.let { add("碳水化合物" to it.withUnit("g")) }
                    entry.fat?.let { add("脂肪" to it.withUnit("g")) }
                }
                detail?.optJSONArray("items")?.let { items ->
                    for (i in 0 until items.length()) {
                        val item = items.getJSONObject(i)
                        val mass = item.optJSONArray("grams")
                        val unit = if (item.optString("portion").endsWith("ml")) "ml" else "g"
                        val weight = if (mass == null) "" else " · ${mass.span()} $unit"
                        val missing = if (item.has("foodId")) "" else " · 未匹配"
                        add(item.getString("name") to (basisLabel(item.getString("basis")) + weight + missing))
                    }
                }
            }
        }
        if (entry.notes.isNotBlank()) add("备注" to entry.notes)
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        pairs.forEachIndexed { index, pair ->
            if (index > 0) HorizontalDivider(color = Rule)
            PairLine(pair.first, pair.second)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EditorSheet(onClose: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(onDismissRequest = onClose, containerColor = CanvasColor,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(.85f).verticalScroll(rememberScrollState())
            .padding(start = 18.dp, end = 18.dp, bottom = 18.dp),
            verticalArrangement = Arrangement.spacedBy(11.dp), content = content)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PickerSheet(title: String, onClose: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onClose, sheetState = state, containerColor = CanvasColor,
        shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp), dragHandle = null) {
        Column(Modifier.fillMaxWidth().statusBarsPadding()
            .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(title, modifier = Modifier.weight(1f), color = Ink, fontSize = 21.sp, fontWeight = FontWeight.Bold)
                IconButton(onClick = onClose) { Icon(Icons.Default.Close, "关闭选择器", tint = Ink) }
            }
            content()
        }
    }
}


@Composable
internal fun PickerTabs(options: List<String>, current: String, onPick: (String) -> Unit) {
    val scroll = rememberScrollState()
    LaunchedEffect(current) { if (current == options.firstOrNull()) scroll.scrollTo(0) }
    Row(Modifier.horizontalScroll(scroll), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        options.forEach { label ->
            val active = label == current
            Surface(onClick = { onPick(label) }, color = if (active) Selected else Color.Transparent,
                shape = RoundedCornerShape(12.dp), modifier = Modifier.semantics { selected = active }) {
                Text(label.ifBlank { "全部" }, Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    color = if (active) Active else Muted, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            }
        }
    }
}

@Composable
fun DayPicker(selected: LocalDate, marked: Set<LocalDate>, onPick: (LocalDate) -> Unit, onClose: () -> Unit) {
    CalendarSheet(selected, marked, "训练日历", "有训练记录", onPick, onClose)
}

@Composable
private fun CalendarSheet(selected: LocalDate, marked: Set<LocalDate>, title: String, marker: String,
    onPick: (LocalDate) -> Unit, onClose: () -> Unit) {
    val today = LocalDate.now()
    var monthKey by rememberSaveable(selected) { mutableStateOf(YearMonth.from(minOf(selected, today)).toString()) }
    val month = YearMonth.parse(monthKey)
    val offset = month.atDay(1).dayOfWeek.value - 1
    val rows = (offset + month.lengthOfMonth() + 6) / 7
    PickerSheet(title, onClose) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(onClick = { monthKey = month.minusMonths(1).toString() },
                    modifier = Modifier.semantics { contentDescription = "上个月" }) { Text("‹", fontSize = 24.sp) }
                Text("${month.year} 年 ${month.monthValue} 月", color = Ink, fontWeight = FontWeight.SemiBold)
                TextButton(onClick = { monthKey = month.plusMonths(1).toString() }, enabled = month < YearMonth.from(today),
                    modifier = Modifier.semantics { contentDescription = "下个月" }) { Text("›", fontSize = 24.sp) }
            }
            Row(Modifier.fillMaxWidth()) {
                "一二三四五六日".forEach { label ->
                    Box(Modifier.weight(1f).height(28.dp), contentAlignment = Alignment.Center) {
                        Text(label.toString(), fontSize = 13.sp, color = Muted)
                    }
                }
            }
            repeat(rows) { week ->
                Row(Modifier.fillMaxWidth()) {
                    repeat(7) { weekday ->
                        val day = week * 7 + weekday - offset + 1
                        if (day !in 1..month.lengthOfMonth()) Spacer(Modifier.weight(1f)) else {
                            val date = month.atDay(day)
                            val enabled = date <= today
                            Box(Modifier.weight(1f).height(42.dp).clip(RoundedCornerShape(10.dp))
                                .background(if (date == selected) Wash else Color.Transparent)
                                .clickable(enabled = enabled) { onPick(date) }
                                .semantics {
                                    contentDescription = date.toString() + if (date in marked) "，$marker" else ""
                                    this.selected = date == selected
                                }, contentAlignment = Alignment.Center) {
                                Text(day.toString(), color = if (enabled) Ink else Muted.copy(alpha = .35f))
                                if (date in marked) Spacer(Modifier.align(Alignment.BottomCenter).padding(bottom = 4.dp)
                                    .size(4.dp).background(Accent, CircleShape))
                            }
                        }
                    }
                }
            }
            HorizontalDivider(color = Rule)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("● $marker", color = Muted, fontSize = 13.sp)
                TextButton(onClick = { onPick(today) }) { Text("今天") }
            }
        }
    }
}
