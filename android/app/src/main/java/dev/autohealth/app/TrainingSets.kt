package dev.autohealth.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TrainingSets(draft: RecordDraft, variable: Boolean) {
    SegmentedTabs(listOf("相同组", "逐组填写"), if (variable) 1 else 0) {
        if ((it == 1) != variable) draft.changeSetMode(it == 1)
    }
    if (!variable) return

    val rows = remember(draft["details"]) { draft.trainingRows() }
    val flags = draft["completed"]
    val count = flags.count { it == '1' }
    var editing by rememberSaveable { mutableStateOf<Int?>(null) }
    var bulk by rememberSaveable { mutableStateOf(false) }
    var scrollLast by remember { mutableStateOf(false) }
    val list = rememberLazyListState()
    LaunchedEffect(rows.size) {
        if (scrollLast && rows.isNotEmpty()) list.scrollToItem(rows.lastIndex)
        scrollLast = false
    }
    Panel {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            if (rows.isEmpty()) TextButton(onClick = { editing = 0 }) { Text("添加一组") }
            else {
                Box(Modifier.heightIn(min = 48.dp), contentAlignment = Alignment.CenterStart) {
                    Text("完成 $count / ${rows.size} 组")
                }
                TextButton(onClick = {
                    draft.update("completed", (if (count == rows.size) "0" else "1").repeat(rows.size))
                }) { Text(if (count == rows.size) "取消全选" else "全部完成") }
            }
            TextButton(onClick = { bulk = true }) { Text("批量填写") }
        }
        if (rows.isNotEmpty()) {
            LazyColumn(state = list, modifier = Modifier.heightIn(max = 340.dp).fillMaxWidth()) {
                itemsIndexed(rows) { index, row ->
                    if (index > 0) HorizontalDivider(color = Rule)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Row(Modifier.weight(1f).heightIn(min = 48.dp).clickable { editing = index },
                            verticalAlignment = Alignment.CenterVertically) {
                            Text("${index + 1}", color = Muted, modifier = Modifier.widthIn(min = 22.dp))
                            Column(Modifier.weight(1f)) {
                                Text("${fmt(row.weight)} kg × ${row.reps} 次", color = Ink)
                                row.rpe?.let { Text("RPE ${fmt(it)}", color = Muted, fontSize = 13.sp) }
                            }
                            Icon(Icons.Default.Edit, contentDescription = "修改第 ${index + 1} 组",
                                tint = Muted, modifier = Modifier.size(18.dp))
                        }
                        Checkbox(checked = flags.getOrNull(index) == '1', onCheckedChange = { draft.toggleSet(index) },
                            modifier = Modifier.semantics { contentDescription = "完成第 ${index + 1} 组" })
                    }
                }
            }
            Text("只保存已勾选的组", color = Muted, fontSize = 13.sp)
        }
        if (rows.size in 1..499) FlowRow {
            TextButton(onClick = { editing = rows.size }) { Text("添加一组") }
            TextButton(onClick = {
                draft.replaceSet(rows.size, rows.last().copy(rpe = null))
                scrollLast = true
            }) { Text("复制末组") }
        }
    }
    if (bulk) BulkSets(draft["details"], { bulk = false }) { sets ->
        if (sets != rows) draft.setTrainingRows(sets)
        bulk = false
    }
    editing?.let { index ->
        SetDialog(index, rows.getOrNull(index), { editing = null }) { set ->
            scrollLast = index == rows.size
            draft.replaceSet(index, set)
            editing = null
        }
    }
}

@Composable
private fun SetDialog(index: Int, initial: SetDetail?, close: () -> Unit, apply: (SetDetail?) -> Unit) {
    var weight by rememberSaveable { mutableStateOf(initial?.let { fmt(it.weight) }.orEmpty()) }
    var reps by rememberSaveable { mutableStateOf(initial?.reps?.toString().orEmpty()) }
    var rpe by rememberSaveable { mutableStateOf(initial?.rpe?.let(::fmt).orEmpty()) }
    val kg = weight.trim().toDoubleOrNull()?.takeIf { it in 0.0..1e9 }
    val times = reps.trim().toIntOrNull()?.takeIf { it in 1..10000 }
    val effort = rpe.trim().toDoubleOrNull()?.takeIf { it in 0.0..10.0 && (it * 2 % 1 == 0.0 || it == initial?.rpe) }
    val validRpe = effort != null || rpe.isBlank()
    AlertDialog(onDismissRequest = close, title = { Text("第 ${index + 1} 组") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                DraftTextField("负重（kg，自重填 0）", weight, { weight = it },
                    keyboard = KeyboardType.Decimal, invalid = weight.isNotBlank() && kg == null)
                DraftTextField("次数（1–10,000）", reps, { reps = it },
                    keyboard = KeyboardType.Number, invalid = reps.isNotBlank() && times == null)
                DraftTextField("RPE（0–10，半级递增，可选）", rpe, { rpe = it },
                    keyboard = KeyboardType.Decimal, invalid = !validRpe)
                if (initial != null) TextButton(onClick = { apply(null) }) {
                    Text("移除本组", color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = { TextButton(enabled = kg != null && times != null && validRpe,
            onClick = { if (kg != null && times != null) apply(SetDetail(kg, times, effort)) }) {
            Text(if (initial == null) "添加" else "修改")
        } },
        dismissButton = { TextButton(onClick = close) { Text("取消") } })
}

@Composable
private fun BulkSets(initial: String, close: () -> Unit, apply: (List<SetDetail>) -> Unit) {
    var text by rememberSaveable { mutableStateOf(initial) }
    var tooLong by rememberSaveable { mutableStateOf(false) }
    val sets = if (tooLong) null else parseSets(text)
    AlertDialog(onDismissRequest = close, title = { Text("批量填写") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("每行一组，依次填 kg、次数和可选 RPE（0–10，半级递增）。最多 500 组。", color = Muted)
                OutlinedTextField(value = text, onValueChange = {
                    tooLong = it.length > 32000
                    if (!tooLong) text = it
                }, minLines = 3, maxLines = 6,
                    modifier = Modifier.fillMaxWidth(), label = { Text("重量、次数、RPE") },
                    placeholder = { Text("60 10\n60 9\n60 8 9") }, isError = text.isNotBlank() && sets == null)
                if (tooLong) Text("内容过长，请缩短后重新输入。", color = MaterialTheme.colorScheme.error)
                else Text("修改后请重新勾选已完成的组。", color = Muted)
            }
        },
        confirmButton = { TextButton(enabled = sets != null, onClick = { sets?.let(apply) }) { Text("填入") } },
        dismissButton = { TextButton(onClick = close) { Text("取消") } })
}
