package dev.autohealth.app

import android.app.Activity
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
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
    var draft by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var partial by remember { mutableStateOf("") }
    var notice by remember { mutableStateOf("") }
    var lab by rememberSaveable { mutableStateOf(false) }
    var alt by rememberSaveable { mutableStateOf(false) }
    val speech = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { response ->
        if (response.resultCode == Activity.RESULT_OK) {
            response.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let {
                draft = (draft + it).take(3000)
            }
        }
    }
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
                notice = if ((e as? ApiError)?.code == 422) "请补充动作、重量和次数等信息后重试。"
                    else "未能确认结果，请刷新历史再重试。"
            } finally { busy = false; partial = "" }
        }
    }
    LaunchedEffect(Unit) { runAction { reload() } }
    LaunchedEffect(planRequest) {
        if (planRequest > 0) {
            mode = "plan"
            if (draft.isBlank()) draft = "请根据已同步的训练和目标，提出下周计划"
            handled()
        }
    }
    LaunchedEffect(turns.size, proposals.size, partial) {
        val count = turns.size + proposals.size + (if (partial.isEmpty()) 0 else 1)
        if (count > 0) list.scrollToItem(count - 1)
    }
    if (lab) {
        CoachLab(alternative) { lab = false }
        return
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onClick = offline, enabled = !busy) { Text("本机回顾") }
            TextButton(onClick = { runAction { reload() } }, enabled = !busy) { Text("刷新历史") }
            TextButton(onClick = { lab = true }, enabled = !busy) { Text("资料与评估") }
        }
        Text("所选模型会收到问题和相关资料片段。按主题还可能发送已同步的目标、近 7 天营养和恢复指标、近 14 天训练明细及已采纳计划标题。主模型可用外部向量服务检索问题。", color = Muted, fontSize = 12.sp)
        LazyColumn(state = list, modifier = Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(vertical = 12.dp)) {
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
                        if (row.getString("kind") == "nutrition") Text("营养数值为估算，请核实。", color = Muted)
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
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for ((key, label) in listOf("chat" to "对话","workout" to "记训练","nutrition" to "记饮食","plan" to "做计划","weekly" to "周报")) {
                FilterChip(selected = mode == key, onClick = { mode = key }, enabled = !busy, label = { Text(label) })
            }
            if (alternative) FilterChip(selected = alt, onClick = { alt = !alt }, enabled = !busy, label = { Text("备用模型") })
        }
        OutlinedTextField(draft, { draft = it.take(3000) }, enabled = !busy, maxLines = 4, modifier = Modifier.fillMaxWidth(),
            placeholder = { Text(if (mode == "weekly") "回顾本周训练与恢复" else "输入文字或使用语音…") })
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(enabled = !busy, onClick = {
                try {
                    speech.launch(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                        .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true))
                } catch (_: android.content.ActivityNotFoundException) { notice = "设备没有可用的语音识别服务" }
            }) { Text("语音转文字") }
            Button(enabled = !busy && (draft.isNotBlank() || mode == "weekly"), onClick = {
                val message = draft.trim().ifBlank { "回顾本周训练与恢复" }
                val body = JSONObject().put("text",message).put("timezone",TimeZone.getDefault().id).put("alt",alt)
                runAction {
                    when (mode) {
                        "chat", "weekly" -> {
                            val response = vm.stream("ai/chat",body.put("mode",mode)) { delta -> partial += delta }
                            turns = turns + response
                        }
                        else -> proposals = proposals + vm.request("ai/parse",body.put("kind",mode))
                    }
                    draft = ""
                }
            }) { Text(if (mode in listOf("chat","weekly")) "发送" else "生成预览") }
        }
    }
}
