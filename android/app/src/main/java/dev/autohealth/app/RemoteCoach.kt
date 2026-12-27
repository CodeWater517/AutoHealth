package dev.autohealth.app

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.util.TimeZone

private fun JSONArray.objects() = List(length()) { getJSONObject(it) }

@Composable
internal fun RemoteCoach(planRequest: Int, handled: () -> Unit, alternative: Boolean, offline: () -> Unit) {
    val vm = LocalHealth.current
    val scope = rememberCoroutineScope()
    val list = rememberLazyListState()
    var turns by remember { mutableStateOf(listOf<JSONObject>()) }
    var proposals by remember { mutableStateOf(listOf<JSONObject>()) }
    var mode by rememberSaveable { mutableStateOf("chat") }
    var draft by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue("")) }
    var hasContext by rememberSaveable { mutableStateOf(false) }
    var options by remember { mutableStateOf(false) }
    var modes by remember { mutableStateOf(false) }
    var privacy by rememberSaveable { mutableStateOf(false) }
    val labels = linkedMapOf("chat" to "对话", "health" to "记健康", "nutrition" to "记饮食",
        "workout" to "记训练", "plan" to "做计划", "weekly" to "周报")
    var busy by remember { mutableStateOf(false) }
    var partial by remember { mutableStateOf("") }
    var notice by remember { mutableStateOf("") }
    var lab by rememberSaveable { mutableStateOf(false) }
    var alt by rememberSaveable { mutableStateOf(false) }
    suspend fun reload() {
        val saved = vm.request("ai/history")
        turns = saved.getJSONArray("history").objects()
        proposals = saved.getJSONArray("proposals").objects()
    }
    fun runAction(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        notice = ""
        scope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                notice = when ((e as? ApiError)?.code) {
                    422 -> "请检查日期、单位和记录内容，一次只提交一项。"
                    404, 503 -> "服务不可用，请重试或切换到本机回顾。"
                    else -> "请刷新历史后重试。"
                }
            } finally { busy = false; partial = "" }
        }
    }
    LaunchedEffect(Unit) { runAction { reload() } }
    LaunchedEffect(planRequest) {
        if (planRequest > 0) {
            mode = "plan"
            if (draft.text.isBlank()) draft = TextFieldValue("请根据已同步的训练和目标，提出下周计划")
            handled()
        }
    }
    LaunchedEffect(turns.size, proposals.size, partial) {
        val count = turns.size + proposals.size + (if (partial.isEmpty()) 0 else 1)
        if (count > 0) list.scrollToItem(count - 1)
    }
    val composerState = rememberSaveableStateHolder()
    if (lab) {
        CoachLab(alternative) { lab = false }
        return
    }
    if (privacy) AlertDialog(onDismissRequest = { privacy = false }, title = { Text("在线教练") },
        text = { Text("在线问答可能将问题、相关记录摘要和资料发给模型供应商。服务器保存问答和待确认建议。照片经你确认后发送给视觉模型，修改已有记录时留在手机上。") },
        confirmButton = { TextButton(onClick = { privacy = false }) { Text("知道了") } })
    Column(Modifier.fillMaxSize().padding(top = 12.dp)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("AI 教练", Modifier.weight(1f), color = Ink, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Box {
                TextButton(onClick = { modes = true }, enabled = !busy && !hasContext) {
                    Text(labels.getValue(mode))
                    Icon(Icons.Default.ArrowDropDown, "切换对话类型")
                }
                DropdownMenu(expanded = modes, onDismissRequest = { modes = false }) {
                    labels.forEach { (key, label) ->
                        DropdownMenuItem(text = { Text(label) }, onClick = { modes = false; mode = key })
                    }
                }
            }
            Box {
                IconButton(onClick = { options = true }) { Icon(Icons.Default.MoreVert, "教练选项", tint = Ink) }
                DropdownMenu(expanded = options, onDismissRequest = { options = false }) {
                    DropdownMenuItem(text = { Text("本机回顾") }, enabled = !busy, onClick = { options = false; offline() })
                    DropdownMenuItem(text = { Text("刷新历史") }, enabled = !busy,
                        onClick = { options = false; runAction { reload() } })
                    DropdownMenuItem(text = { Text("资料与评估") }, enabled = !busy, onClick = { options = false; lab = true })
                    if (alternative) DropdownMenuItem(text = { Text(if (alt) "切换主模型" else "切换备用模型") },
                        enabled = !busy, onClick = { options = false; alt = !alt })
                    DropdownMenuItem(text = { Text("数据使用说明") }, onClick = { options = false; privacy = true })
                }
            }
            QuickAddButton()
        }
        LazyColumn(state = list, modifier = Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp)) {
            if (!busy && turns.isEmpty() && proposals.isEmpty()) item {
                CoachWelcome()
            }
            items(turns) { row ->
                Text(row.getString("question"), color = Muted)
                Text(row.getString("answer"), color = Ink, lineHeight = 23.sp)
                row.optJSONArray("references")?.objects()?.forEachIndexed { i, ref ->
                    Text("[${i+1}] ${ref.getString("title")} · ${ref.optString("source")} · 第 ${ref.optInt("page")} 页", fontSize = 12.sp, color = Muted)
                }
            }
            items(proposals, key = { it.getString("id") }) { row ->
                Panel {
                    SectionTitle("核对后保存")
                    Text(row.getString("raw_text"), color = Muted)
                    val data = row.getJSONObject("data")
                    if (row.getString("kind") == "plan") {
                        Text(data.getString("title"))
                        Text(data.getString("goal"), color = Muted)
                        data.getJSONArray("exercises").objects().forEach {
                            val kg = if (it.isNull("weight")) "" else " · ${fmt(it.getDouble("weight"))} kg"
                            Text("${it.getString("name")} · ${it.getInt("sets")} 组 × ${it.getInt("reps")} 次$kg")
                        }
                    } else {
                        EntryDetail(readEntry(row.getString("id"),row.getString("kind"),data))
                    }
                    Row {
                        for (accept in listOf(true,false)) {
                            TextButton(enabled = !busy, onClick = {
                                runAction {
                                    vm.request("ai/confirm", JSONObject().put("id",row.getString("id")).put("accept",accept))
                                    if (accept) vm.sync()
                                    notice = if (accept) "已确认，正在同步" else "已拒绝"
                                    reload()
                                }
                            }) { Text(if (accept) "确认保存" else "拒绝") }
                        }
                    }
                }
            }
            if (partial.isNotEmpty()) item { Text(partial, color = Ink) }
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (notice.isNotEmpty()) Text(notice, color = Muted)
        composerState.SaveableStateProvider("composer") {
            CoachComposer(draft, { draft = it }, onSend = {
                val message = draft.text.trim().ifBlank { "回顾本周训练与恢复" }
                val body = JSONObject().put("text", message).put("timezone", TimeZone.getDefault().id).put("alt", alt)
                runAction {
                    when (mode) {
                        "chat", "weekly" -> {
                            val response = vm.stream("ai/chat", body.put("mode",mode)) { delta -> partial += delta }
                            turns = turns + response
                        }
                        else -> proposals = proposals + vm.request("ai/parse",body.put("kind",mode))
                    }
                    draft = TextFieldValue("")
                }
            }, online = true, enabled = !busy, mode = mode, onContextChanged = { hasContext = it }, placeholder = when (mode) {
                "weekly" -> "回顾本周…"
                "health" -> "体重 70.5 kg"
                "workout" -> "描述一次训练…"
                "nutrition" -> "描述这一餐…"
                "plan" -> "说说你的目标…"
                else -> "提问或记录…"
            })
        }
    }
}
