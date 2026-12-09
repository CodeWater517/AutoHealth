package dev.autohealth.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
            sessionId = if (initial != null) initial.sessionId else this["sessionId"].takeIf { kind == Kind.Training })
        return when (kind) {
            Kind.Health -> result.copy(name = initial?.takeIf { it.measure == this["measure"] }?.name ?: this["measure"],
                measure = this["measure"], amount = number("amount"), measuredTime = parseMeasurementTime(this["measuredTime"]),
                source = initial?.source?.ifBlank { "手动记录" } ?: "手动记录")
            Kind.Food -> result.copy(meal = this["meal"], amount = number("amount"),
                protein = number("protein"), carbs = number("carbs"), fat = number("fat"))
            Kind.Training -> if (cardio) {
                val imported = initial?.takeIf { it.isCardio }
                result.copy(duration = number("duration"), distance = number("distance"), burn = number("burn"),
                    amount = imported?.amount, rpe = imported?.rpe)
            } else {
                if (this["variable"] == "true") {
                    val rows = requireNotNull(parseSets(this["details"]))
                    val imported = initial?.takeIf { it.setDetails.isNotEmpty() }
                    return result.copy(setDetails = rows, sets = rows.size, duration = number("duration"), burn = number("burn"),
                        distance = initial?.takeUnless { it.isCardio }?.distance,
                        amount = imported?.amount, reps = imported?.reps, rpe = imported?.rpe)
                }
                result.copy(amount = number("amount"), sets = number("sets")?.toInt(),
                    distance = initial?.takeUnless { it.isCardio }?.distance,
                    reps = number("reps")?.toInt(), rpe = number("rpe"), duration = number("duration"), burn = number("burn"))
            }
        }
    }

    companion object {
        val saver = mapSaver(save = { it: RecordDraft -> it.fields.toMap() },
            restore = { saved -> RecordDraft(saved.mapValues { it.value as String }) })

        fun from(entry: Entry?, date: LocalDate) = RecordDraft(mapOf(
            "variable" to (!entry?.setDetails.isNullOrEmpty()).toString(),
            "details" to entry?.setDetails.orEmpty().setText(),
            "sessionId" to (entry?.sessionId ?: UUID.randomUUID().toString()),
            "id" to (entry?.id ?: UUID.randomUUID().toString()), "name" to entry?.name.orEmpty(),
            "date" to (entry?.date ?: date).toString(), "notes" to entry?.notes.orEmpty(),
            "measuredTime" to entry?.measuredTime?.format(measurementTimeFormat).orEmpty(),
            "meal" to entry?.meal.orEmpty(), "measure" to (entry?.measure ?: "体重"),
            "amount" to entry?.amount.editable(), "sets" to entry?.sets?.toString().orEmpty(),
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
            NumericField("amount", "负重（kg，自重动作可填 0）"),
            NumericField("sets", "组数", minimum = 1.0, maximum = 500.0, step = 1.0),
            NumericField("reps", "每组次数", minimum = 1.0, maximum = 10000.0, step = 1.0),
            NumericField("rpe", "主观用力程度（RPE，1–10，可选）", optional = true, minimum = 1.0, maximum = 10.0, step = 0.5),
            NumericField("duration", "本动作时长（分钟，可选）", optional = true, minimum = 0.1), burn
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun RecordEditor(
    kind: Kind, initial: Entry?, defaultDate: LocalDate, entries: List<Entry>,
    onBack: () -> Unit, onDelete: () -> Unit, onSave: (Entry) -> Unit
) {
    val draft = rememberSaveable(kind, initial?.id, saver = RecordDraft.saver) { RecordDraft.from(initial, defaultDate) }
    var preview by rememberSaveable(kind, initial?.id) { mutableStateOf(false) }
    var showMacros by rememberSaveable(kind, initial?.id) {
        mutableStateOf(kind == Kind.Food && macroLabels.keys.any { draft[it].isNotBlank() })
    }
    var picker by rememberSaveable { mutableStateOf("") }
    var submitted by rememberSaveable { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val back = { if (preview) preview = false else onBack() }
    BackHandler(enabled = preview && picker.isEmpty()) { preview = false }
    val cardio = if (initial != null && draft["name"] == initial.name) initial.isCardio
        else draft["name"] in exercises["有氧"].orEmpty()
    val variable = kind == Kind.Training && !cardio && draft["variable"] == "true"
    val fields = numericFields(kind, draft["measure"], cardio).filterNot {
        variable && it.key in listOf("sets", "reps", "rpe", "amount")
    }
    val date = LocalDate.parse(draft["date"])
    val invalidTime = kind == Kind.Health && draft["measuredTime"].isNotBlank() &&
        parseMeasurementTime(draft["measuredTime"]) == null
    val issue = when {
        kind == Kind.Training && draft["name"].isBlank() -> "请选择动作"
        kind == Kind.Food && draft["name"].isBlank() -> "请输入餐食名称"
        date.isAfter(LocalDate.now()) -> "请选择今天或之前的日期"
        variable && parseSets(draft["details"]) == null -> "每行输入重量、次数和可选 RPE（0–10，半级递增），最多 500 组"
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
        Panel(tinted = true) { EntryDetail(record) }
        Primary("确认保存") { onSave(record) }
        return
    }
    Heading(if (kind == Kind.Training) "填写训练卡" else "记录${kind.label}")
    Column(verticalArrangement = Arrangement.spacedBy(13.dp)) {
        when (kind) {
            Kind.Training -> PickerTrigger("动作名称", draft["name"].ifBlank { "请选择动作" }, false) {
                focus.clearFocus(); picker = "move"
            }
            Kind.Health -> OptionField("测量指标", draft["measure"], measures.keys.toList()) { metric ->
                if (metric != draft["measure"]) {
                    draft.update("measure", metric)
                    draft.update("amount", "")
                }
            }
            Kind.Food -> {
                DraftTextField("餐食名称", draft["name"], { draft.update("name", it.take(80)) },
                    invalid = submitted && draft["name"].isBlank())
                OptionField("餐次（可选）", draft["meal"], mealOptions) { draft.update("meal", it) }
            }
        }
        if (kind != Kind.Training || draft["name"].isNotBlank()) {
            if (kind == Kind.Training && !cardio) {
                OptionField("组间变化", if (variable) "逐组填写" else "相同组", listOf("相同组", "逐组填写")) {
                    draft.update("variable", (it == "逐组填写").toString())
                }
                if (variable) OutlinedTextField(value = draft["details"], onValueChange = { draft.update("details", it.take(16000)) },
                    label = { Text("每行一组 · kg 次数 RPE（可选）") }, placeholder = { Text("60 10\n60 9\n60 8 9") },
                    minLines = 3, isError = submitted && parseSets(draft["details"]) == null, modifier = Modifier.fillMaxWidth())
            }
            if (kind == Kind.Training && initial == null) {
                val last = entries.firstOrNull { it.kind == Kind.Training && it.date == date && it.sessionId != null }
                if (last != null) Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = draft["sessionId"] == last.sessionId, onCheckedChange = {
                        draft.update("sessionId", if (it) requireNotNull(last.sessionId) else UUID.randomUUID().toString())
                    })
                    Text("与当天的「${last.name}」归为同一次训练")
                }
            }
            fields.forEachIndexed { index, field ->
                when (field.key) {
                    "sets" -> Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        listOf(field, fields[index + 1]).forEach { item ->
                            NumberField(draft, item, submitted, Modifier.weight(1f))
                        }
                    }
                    "reps" -> Unit
                    "protein", "carbs", "fat" -> {
                        if (field.key == "protein") {
                            TextButton(onClick = { showMacros = !showMacros }) {
                                Text(if (showMacros) "收起营养素" else "填写营养素（可选）")
                            }
                        }
                        if (showMacros) NumberField(draft, field, submitted)
                    }
                    else -> NumberField(draft, field, submitted)
                }
            }
        }
        PickerTrigger("记录日期", draft["date"], true) { focus.clearFocus(); picker = "day" }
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

    if (initial != null) TextButton(onClick = onDelete) { Text("删除记录", color = MaterialTheme.colorScheme.error) }
    if (picker == "move") {
        val choices = exercises.values.flatten() + listOfNotNull(initial?.name).filter { it.isNotBlank() }
        ExercisePicker(choices.distinct(), draft["name"], { draft.update("name", it); picker = "" }, { picker = "" }, entries)
    }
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
    modifier: Modifier = Modifier, keyboard: KeyboardType = KeyboardType.Text, invalid: Boolean = false) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, color = Ink, fontSize = 14.sp, fontWeight = FontWeight.Medium)
        OutlinedTextField(value = value, onValueChange = onChange,
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = label }, singleLine = true,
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
                    add("负重" to entry.amount.withUnit("kg"))
                    add("组数" to entry.sets?.let { "$it 组" }.orEmpty().ifBlank { "未记录" })
                    add("每组次数" to entry.reps?.let { "$it 次" }.orEmpty().ifBlank { "未记录" })
                    val capacity = if (entry.amount != null && entry.sets != null && entry.reps != null)
                        entry.amount * entry.sets * entry.reps else null
                    add("总训练量" to capacity.withUnit("kg"))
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
                add("热量" to entry.valueLabel)
                entry.protein?.let { add("蛋白质" to it.withUnit("g")) }
                entry.carbs?.let { add("碳水化合物" to it.withUnit("g")) }
                entry.fat?.let { add("脂肪" to it.withUnit("g")) }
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
    ModalBottomSheet(onDismissRequest = onClose, containerColor = Color(0xFFFAFCF9),
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(.85f).verticalScroll(rememberScrollState())
            .padding(start = 18.dp, end = 18.dp, bottom = 18.dp),
            verticalArrangement = Arrangement.spacedBy(11.dp), content = content)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PickerSheet(title: String, onClose: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onClose, sheetState = state, containerColor = Color(0xFFFAFCF9),
        shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp), dragHandle = null) {
        Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(title, modifier = Modifier.weight(1f), color = Ink, fontSize = 21.sp, fontWeight = FontWeight.Bold)
                IconButton(onClick = onClose) { Icon(Icons.Default.Close, "关闭选择器", tint = Ink) }
            }
            content()
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ExercisePicker(choices: List<String>, selected: String, onPick: (String) -> Unit,
    onClose: () -> Unit, entries: List<Entry>) {
    var query by rememberSaveable { mutableStateOf("") }
    var group by rememberSaveable { mutableStateOf("") }
    val stats = remember(entries) { entries.filter { it.kind == Kind.Training }.groupBy { it.name } }
    val groups = remember(choices) {
        choices.distinct().groupBy { name -> exercises.entries.firstOrNull { name in it.value }?.key ?: "其他动作" }
    }
    PickerSheet("选择动作", onClose) {
        OutlinedTextField(query, { query = it }, singleLine = true, placeholder = { Text("搜索动作或部位") },
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = "搜索训练动作" }, shape = RoundedCornerShape(12.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            (listOf("") + groups.keys).forEach { name ->
                Surface(onClick = { group = name }, color = if (name == group) Wash else Color.White,
                    shape = RoundedCornerShape(10.dp), border = BorderStroke(1.dp, Rule),
                    modifier = Modifier.semantics { this.selected = name == group }) {
                    Text(name.ifBlank { "全部" }, modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                        color = Ink, fontSize = 13.sp)
                }
            }
        }
        val queryText = query.trim()
        val visible = groups.filterKeys { group.isBlank() || group == it }.mapValues { (category, names) ->
            names.filter { "$it $category".contains(queryText, ignoreCase = true) }
        }.filterValues { it.isNotEmpty() }
        key(queryText, group) {
            LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false), contentPadding = PaddingValues(bottom = 12.dp)) {
                if (visible.isEmpty()) item { Text("没有匹配的训练动作", color = Muted, modifier = Modifier.padding(12.dp)) }
                visible.forEach { (category, names) ->
                    item { Text(category, color = Muted, fontSize = 13.sp, modifier = Modifier.padding(6.dp)) }
                    items(names, key = { it }) { name ->
                        val history = stats[name].orEmpty()
                        val caption = history.maxOfOrNull { it.date }?.let { "最近 $it　${history.size} 条" }
                        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(11.dp))
                            .background(if (name == selected) Wash else Color.Transparent)
                            .clickable { onPick(name) }.semantics { this.selected = name == selected }.padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(name, color = Ink, fontWeight = FontWeight.SemiBold)
                                if (caption != null) Text(caption, color = Muted, fontSize = 12.sp)
                            }
                            if (name == selected) Text("✓", color = Ink)
                        }
                    }
                }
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
                                    .size(4.dp).background(Color(0xFF36714C), CircleShape))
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
