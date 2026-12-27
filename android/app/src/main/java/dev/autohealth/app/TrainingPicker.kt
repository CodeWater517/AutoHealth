package dev.autohealth.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.util.UUID

@Composable
internal fun TrainingSessionField(draft: RecordDraft, entries: List<Entry>, day: LocalDate) {
    val options = remember(entries, day) { sessionsOn(entries, day) }
    if (options.isEmpty()) return
    if (options.size == 1) {
        val (id, label) = options.entries.single()
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = draft["sessionId"] == id, onCheckedChange = {
                draft.update("sessionId", if (it) id else UUID.randomUUID().toString())
            }, modifier = Modifier.semantics { contentDescription = "与${label}归为同一次训练" })
            Text("与当天的「$label」归为同一次训练")
        }
    } else {
        val separate = "单独记录"
        OptionField("归入当天训练", options[draft["sessionId"]] ?: separate, listOf(separate) + options.values) { label ->
            val session = options.entries.firstOrNull { it.value == label }?.key
            draft.update("sessionId", session ?: UUID.randomUUID().toString())
        }
    }
}

@Composable
internal fun TrainingChoice(
    draft: RecordDraft, entries: List<Entry>, date: LocalDate, creating: Boolean, picking: Boolean,
    open: () -> Unit, close: () -> Unit, changed: () -> Unit
) {
    val state by LocalHealth.current.state.collectAsState()
    val index = remember(entries) { TrainingIndex(entries) }
    val plans = remember(state.records) { activeMoves(state.records) }
    val name = draft["name"]
    val cardio = draft["cardio"] == "true"
    var next by rememberSaveable { mutableStateOf("") }
    var timed by rememberSaveable { mutableStateOf(false) }
    var replacement by remember(name, date, plans, index) { mutableStateOf<TrainingTemplate?>(null) }

    fun choose(move: String, isCardio: Boolean) {
        close()
        if (move == name) return
        if (draft.hasTrainingValues()) {
            next = move
            timed = isCardio
        } else {
            draft.selectExercise(move, isCardio)
            changed()
        }
    }

    PickerTrigger("动作名称", name.ifBlank { "请选择动作" }, false, open)
    if (picking) {
        val planned = plans.map { it.name }.filterNot(index::isCardio)
        val choices = exercises.values.flatten() + index.names + planned + listOf(name).filter { it.isNotBlank() }
        ExercisePicker(choices.distinct(), name, { choose(it, index.isCardio(it)) }, close, entries, planned, ::choose, index)
    }
    if (next.isNotBlank()) {
        val retain = cardio == timed
        AlertDialog(onDismissRequest = { next = "" }, title = { Text("换为「$next」？") },
            text = { Text(if (retain) "保留已填参数，请核对后再保存。" else "记录方式不同，将清空训练参数，保留日期与备注。") },
            confirmButton = { TextButton(onClick = {
                if (retain) draft.update("name", next) else draft.selectExercise(next, timed)
                next = ""
                changed()
            }) { Text("更换动作") } },
            dismissButton = { TextButton(onClick = { next = "" }) { Text("取消") } })
    }
    if (!creating) return
    val suggestions = remember(index, name, date, cardio, plans) {
        if (name.isBlank()) index.shortcuts(date)
        else listOfNotNull(index.previous(name, cardio, date)?.asTemplate()) +
                plans.filter { !cardio && it.name == name }
    }
    if (suggestions.isEmpty()) return
    fun applyTemplate(template: TrainingTemplate) {
        if (name.isBlank()) draft.selectExercise(template.name, template.duration != null)
        draft.useTraining(template)
        replacement = null
        changed()
    }
    Panel(tinted = true) {
        if (name.isBlank()) SectionTitle("最近动作")
        suggestions.forEach { template ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(if (name.isBlank()) template.name else template.label, color = Muted, fontSize = 13.sp)
                    Text(template.summary, color = Ink, fontWeight = FontWeight.Medium)
                }
                TextButton(onClick = {
                    if (draft.hasTrainingValues()) replacement = template else applyTemplate(template)
                }, modifier = Modifier.semantics { contentDescription = "套用${template.name}，${template.label}" }) {
                    Text("套用")
                }
            }
        }
    }
    replacement?.let { template ->
        AlertDialog(onDismissRequest = { replacement = null }, title = { Text("套用${template.label}？") },
            text = { Text("将替换" + (if (cardio) "时长和距离" else "组数、次数和负重，清除已勾选的组与用力程度") + "。日期与备注保留。") },
            confirmButton = { TextButton(onClick = { applyTemplate(template) }) { Text("替换") } },
            dismissButton = { TextButton(onClick = { replacement = null }) { Text("取消") } })
    }
}

@Composable
internal fun ExercisePicker(
    choices: List<String>, selected: String, onPick: (String) -> Unit, onClose: () -> Unit, entries: List<Entry>,
    planned: List<String> = emptyList(), onCustom: ((String, Boolean) -> Unit)? = null,
    source: TrainingIndex? = null
) {
    var query by rememberSaveable { mutableStateOf("") }
    var group by rememberSaveable { mutableStateOf("") }
    val index = source ?: remember(entries) { TrainingIndex(entries) }
    val groups = remember(choices, index, planned) { index.groups(choices, planned) }
    val term = query.trim()
    val visible = remember(groups, group, term) {
        val seen = mutableSetOf<String>()
        groups.filterKeys { group !in groups || group == it }.mapValues { (_, moves) ->
            moves.filter { seen.add(it) && matchesExercise(it, term) }
        }.filterValues { it.isNotEmpty() }
    }
    PickerSheet("选择动作", onClose) {
        OutlinedTextField(query, { query = it.take(201); group = "" }, singleLine = true,
            placeholder = { Text(if (onCustom != null) "搜索或输入新动作" else "搜索动作或部位") },
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = "搜索训练动作" },
            shape = RoundedCornerShape(12.dp))
        val shortcuts = listOf("最近", "常用", "有氧").filter { it in groups }
        val options = listOf("") + shortcuts + (groups.keys - shortcuts.toSet())
        PickerTabs(options, group.takeIf { it in groups }.orEmpty()) { group = it }
        key(term, group) {
            LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false), contentPadding = PaddingValues(bottom = 12.dp)) {
                if (visible.isEmpty()) item { Text("没有匹配的训练动作", color = Muted, modifier = Modifier.padding(10.dp)) }
                visible.forEach { (category, names) ->
                    if (group.isBlank()) item {
                        Text(category, color = Muted, fontSize = 13.sp, modifier = Modifier.padding(8.dp))
                    }
                    items(names, key = { it }) { name ->
                        val history = index.history(name)
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(11.dp))
                            .background(if (name == selected) Wash else Color.Transparent)
                            .clickable { onPick(name) }.semantics { this.selected = name == selected }.padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Text(name, Modifier.weight(1f), color = Ink, fontWeight = FontWeight.SemiBold)
                                    if (history.size > 1) Text("${history.size} 条", color = Muted, fontSize = 13.sp)
                                }
                                history.firstOrNull()?.let { last ->
                                    val summary = remember(last) { last.asTemplate().summary }
                                    Text("${last.date} · $summary", color = Muted, fontSize = 13.sp)
                                }
                            }
                            if (name == selected) Text("✓", color = Active)
                        }
                    }
                }
                if (onCustom != null && term.isNotBlank() && term !in choices) item {
                    HorizontalDivider(color = Rule)
                    if (term.length > 200) Text("动作名最多 200 字", color = MaterialTheme.colorScheme.error)
                    else {
                        Text("自定义「$term」", color = Ink, modifier = Modifier.padding(top = 10.dp))
                        Row {
                            TextButton(onClick = { onCustom(term, false) }) { Text("力量 · 按组") }
                            TextButton(onClick = { onCustom(term, true) }) { Text("有氧 · 计时") }
                        }
                    }
                }
            }
        }
    }
}
