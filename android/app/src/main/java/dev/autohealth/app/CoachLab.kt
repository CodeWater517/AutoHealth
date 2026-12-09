package dev.autohealth.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject

@Composable
internal fun CoachLab(alternative: Boolean, back: () -> Unit) {
    val vm = LocalHealth.current
    val scope = rememberCoroutineScope()
    var text by remember { mutableStateOf("") }
    var title by remember { mutableStateOf("") }
    var source by remember { mutableStateOf("") }
    var inspect by remember { mutableStateOf("") }
    var comparison by remember { mutableStateOf("") }
    var query by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("") }
    fun launchJob(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        notice = ""
        scope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { notice = "请求失败，请检查网络和模型配置。" }
            finally { busy = false }
        }
    }
    suspend fun load() {
        val docs = vm.request("ai/knowledge").getJSONArray("documents")
        val runs = vm.request("ai/runs").getJSONArray("runs")
        val outcomes = vm.request("ai/interventions").getJSONArray("interventions")
        inspect = buildString {
            appendLine("资料库 · ${docs.length()} 份")
            for (i in 0 until docs.length()) {
                val doc = docs.getJSONObject(i)
                appendLine("${doc.getString("title")} · ${doc.getInt("chunks")} 段 · ${doc.getString("source")}")
            }
            appendLine("\n计划跟踪 · ${outcomes.length()} 次采纳")
            for (i in 0 until outcomes.length()) {
                val outcome = outcomes.getJSONObject(i)
                val before = outcome.getJSONObject("baseline").getInt("training_days")
                val after = outcome.optJSONObject("after")?.getInt("training_days")
                appendLine("${outcome.getString("date")} · ${outcome.getJSONObject("data").getString("title")}")
                appendLine("此前 7 天训练 $before 天 · " + (after?.let { "之后 7 天训练 $it 天" } ?: "7 天后回顾"))
            }
            appendLine("\n最近的模型运行")
            for (i in 0 until minOf(runs.length(), 15)) {
                val run = runs.getJSONObject(i)
                val tokens = if (run.isNull("tokens")) "用量未知" else "${run.getInt("tokens")} tokens"
                appendLine("${run.optString("skill")} · ${run.getString("model")} · ${run.getString("status")} · ${run.getInt("duration_ms")} ms · $tokens")
            }
        }
    }
    LaunchedEffect(Unit) { launchJob { load() } }
    BackHandler(onBack = back)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        TextButton(onClick = back) { Text("‹ 返回教练") }
        Heading("资料与评估")
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (notice.isNotEmpty()) Text(notice, color = Muted)
        Panel {
            SectionTitle("添加资料")
            Text("仅导入你有权使用的文字。配置向量模型后，资料将发给该模型建立索引。", color = Muted)
            DraftTextField("标题", title, { title = it.take(200) })
            DraftTextField("来源或网址", source, { source = it.take(500) })
            OutlinedTextField(text, { text = it.take(10000) }, label = { Text("资料正文") }, minLines = 3, maxLines = 6)
            Button(enabled = !busy && title.isNotBlank() && text.isNotBlank() && source.isNotBlank(), onClick = {
                launchJob {
                    vm.request("ai/knowledge", JSONObject().put("title", title).put("source", source).put("content", text))
                    title = ""; source = ""; text = ""; notice = "已导入"; load()
                }
            }) { Text("导入资料") }
        }
        if (alternative) Panel {
            SectionTitle("对比模型")
            Text("问题及相关资料将分别发送给主模型和备用模型，计为两次调用。", color = Muted)
            DraftTextField("对比问题", query, { query = it.take(1000) })
            Button(enabled = !busy && query.isNotBlank(), onClick = {
                launchJob {
                    comparison = ""
                    for (alt in listOf(false, true)) {
                        val response = vm.stream("ai/chat", JSONObject().put("text", query).put("alt", alt)) {}
                        comparison += (if (alt) "\n\n备用模型\n" else "主模型\n") + response.getString("answer")
                    }
                    load()
                }
            }) { Text("运行对比") }
            Text(comparison)
        }
        if (inspect.isNotBlank()) Panel { Text(inspect, color = Ink) }
        TextButton(onClick = { launchJob { load() } }, enabled = !busy) { Text("刷新") }
    }
}
