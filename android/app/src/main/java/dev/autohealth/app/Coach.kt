package dev.autohealth.app

import android.content.SharedPreferences
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowForward
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate

private val prompts = listOf("这周练了什么？", "最近体重是多少？", "给我一个记录计划")

private data class Turn(val question: String, val topic: String, val answer: String, val exercise: String = "",
                        val planGoal: String? = null)

fun planTitle(goal: String) = when (goal) {
    "维持体重" -> "体重周回顾"
    "体能提升" -> "有氧时长回顾"
    else -> "训练后补录"
}

private fun decimalLabel(value: BigDecimal): String =
    value.setScale(2, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()

private fun planAnswer(goal: String, ordered: List<Entry>, today: LocalDate): String {
    val recent = ordered.filter { it.date in today.minusDays(29)..today }
    val details = when (goal) {
        "维持体重" -> {
            val weights = recent.filter { it.kind == Kind.Health && it.measure == "体重" && it.amount != null }
            val days = weights.distinctBy { it.date }
            val history = when (days.size) {
                0 -> "近 30 天还没有体重记录。"
                1 -> "近 30 天只记录了 1 天体重，${days.first().measurementLabel} 的读数是 ${days.first().valueLabel}。还需要另一天的测量来比较。"
                else -> {
                    val first = days.last()
                    val last = days.first()
                    val change = BigDecimal.valueOf(last.amount!!) - BigDecimal.valueOf(first.amount!!)
                    val delta = when (change.signum()) {
                        0 -> "持平"
                        1 -> "增加 ${decimalLabel(change)} kg"
                        else -> "减少 ${decimalLabel(change.abs())} kg"
                    }
                    "近 30 天有 ${days.size} 天的体重记录。\n${first.measurementLabel}　${first.valueLabel}\n${last.measurementLabel}　${last.valueLabel}\n两次测量$delta。"
                }
            }
            "$history\n使用体脂秤时，尽量在相近的时段称重，记下读数和测量时间。周末回顾本周的体重变化。"
        }
        "体能提升" -> {
            val cardio = recent.filter { it.isCardio }
            val history = if (cardio.isEmpty()) "近 30 天还没有记录有氧时长。" else {
                val minutes = cardio.fold(BigDecimal.ZERO) { sum, entry -> sum + BigDecimal.valueOf(entry.duration!!) }
                "近 30 天记录了 ${cardio.size} 条有氧训练，共 ${decimalLabel(minutes)} 分钟。"
            }
            "$history\n下次有氧训练后记下项目和时长，有距离时也一并填写。周末比较同一项目的记录。"
        }
        else -> {
            val strength = recent.filter { it.kind == Kind.Training && !it.isCardio }
            val history = if (strength.isEmpty()) "近 30 天还没有力量训练记录。" else {
                val latest = strength.first()
                "近 30 天在 ${strength.distinctBy { it.date }.size} 天里记录了 ${strength.size} 条力量训练，最近一条是「${latest.name}」（${latest.valueLabel}）。"
            }
            "$history\n每次力量训练后记下动作、负重、组数和次数。周末选一个重复练过的动作，对照两次记录。"
        }
    }
    return "针对「$goal」，建议采用「${planTitle(goal)}」。\n$details"
}

private fun readChat(prefs: SharedPreferences): List<Turn> {
    val json = prefs.getString("chat", null) ?: return emptyList()
    val rows = JSONArray(json)
    return List(rows.length()) { index ->
        val row = rows.getJSONObject(index)
        val topic = row.getString("topic")
        // Earlier versions offered only the post-workout logging plan, regardless of the profile goal.
        val planGoal = if (topic == "plan") row.optString("planGoal", "增肌") else null
        Turn(row.getString("question"), topic, row.getString("answer"), row.optString("exercise", ""), planGoal)
    }
}

private fun writeChat(prefs: SharedPreferences, chat: List<Turn>) {
    val rows = JSONArray()
    chat.forEach { turn ->
        rows.put(JSONObject().put("question", turn.question).put("topic", turn.topic)
            .put("answer", turn.answer).put("exercise", turn.exercise).put("planGoal", turn.planGoal))
    }
    prefs.edit().putString("chat", rows.toString()).remove("chat_draft").apply()
}

private fun reply(question: String, entries: List<Entry>, previous: Turn?, goal: String): Turn {
    val ordered = entries.sortedWith(healthMeasurementOrder)
    val today = LocalDate.now()
    val named = ordered.firstOrNull { it.kind == Kind.Training && it.name in question }?.name
    fun mentions(vararg phrases: String) = phrases.any { it in question }

    val topic = when {
        mentions("目标", "计划", "安排") -> "plan"
        mentions("吃", "餐", "饮食", "热量") -> "food"
        mentions("体重", "称重") -> "health"
        named != null || mentions("练", "周报", "回顾", "运动", "重量", "组数") -> "training"
        mentions("具体", "详细", "上次", "最近", "记录", "哪些", "明细", "多少", "展开", "然后", "再说", "这个动作", "它的") ->
            previous?.topic ?: "other"
        else -> "other"
    }
    var exercise = ""
    val planGoal = if (topic == "plan") {
        if (mentions("目标", "计划", "安排")) goal else previous?.planGoal ?: goal
    } else null
    val answer = when (topic) {
        "plan" -> planAnswer(requireNotNull(planGoal), ordered, today)
        "food" -> {
            val meals = ordered.filter { it.kind == Kind.Food && it.date == today }
            if (meals.isEmpty()) "今天还没有饮食记录。可以在「数据 → 饮食」里补一条。"
            else {
                val recorded = meals.mapNotNull { it.amount }
                val pending = meals.size - recorded.size
                val total = decimalLabel(recorded.fold(BigDecimal.ZERO) { sum, kcal -> sum + BigDecimal.valueOf(kcal) })
                val summary = when {
                    recorded.isEmpty() -> "热量均待补"
                    pending > 0 -> "已填热量小计 $total kcal，另有 $pending 条热量待补"
                    else -> "合计 $total kcal"
                }
                "今天记了 ${meals.size} 条饮食，$summary。\n" + meals.joinToString("\n") { "${it.name}　${it.valueLabel}" }
            }
        }
        "health" -> {
            val weights = ordered.filter { it.kind == Kind.Health && it.measure == "体重" }
            val latest = weights.firstOrNull()
            if (latest == null) "还没有体重记录。可以在「数据 → 健康」里补一条。"
            else "最近的体重记录是 ${latest.measurementLabel}，${latest.valueLabel}。" +
                (weights.getOrNull(1)?.let { "\n另一条记录是 ${it.measurementLabel}，${it.valueLabel}。" } ?: "")
        }
        "training" -> {
            exercise = named ?: if (mentions("上次", "这个动作", "它的")) previous?.exercise.orEmpty() else ""
            val records = ordered.filter {
                it.kind == Kind.Training && if (exercise.isNotEmpty()) it.name == exercise else it.date in today.minusDays(6)..today
            }
            if (records.isEmpty()) "近七天还没有训练记录。保存一条训练后再来问我。"
            else {
                val intro = if (exercise.isNotEmpty()) "「$exercise」最近的记录" else "近七天有 ${records.size} 条训练记录"
                "$intro。\n" + records.take(3).joinToString("\n\n") { "${it.date.toString().takeLast(5)}　${it.name}\n${it.valueLabel}" }
            }
        }
        else -> "在线模型未启用或当前离线。我可以根据这台设备里的记录回顾训练、体重和饮食，也可以帮你查看记录计划。你想先看哪一项？"
    }
    return Turn(question, topic, answer, exercise, planGoal)
}

@Composable
fun CoachScreen(entries: List<Entry>, goal: String, adoptedGoal: String?, onAdopt: (String) -> Unit,
                planRequest: Int, onPlanHandled: () -> Unit, onViewRecords: (String) -> Unit) {
    val context = LocalContext.current
    val api = LocalHealth.current
    var available by remember { mutableStateOf<Boolean?>(null) }
    var alternative by remember { mutableStateOf(false) }
    var local by rememberSaveable { mutableStateOf(false) }
    var check by remember { mutableIntStateOf(0) }
    LaunchedEffect(check) {
        try {
            val status = api.request("ai/status")
            alternative = status.optBoolean("alternative")
            available = status.optBoolean("enabled")
        } catch (_: java.io.IOException) { available = false }
    }
    if (available == true && !local) {
        RemoteCoach(planRequest, onPlanHandled, alternative) { local = true }
        return
    }
    val prefs = remember(context) { context.getSharedPreferences("frontend", 0) }
    var turns by remember(prefs) { mutableStateOf(readChat(prefs)) }
    var draft by rememberSaveable(stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(prefs.getString("chat_draft", "").orEmpty()))
    }
    val listState = rememberLazyListState()

    fun send(input: String) {
        val question = input.trim().take(1000)
        if (question.isEmpty()) return
        turns = turns + reply(question, entries, turns.lastOrNull(), goal)
        writeChat(prefs, turns)
        draft = TextFieldValue("")
    }
    DisposableEffect(prefs) {
        onDispose { prefs.edit().putString("chat_draft", draft.text).apply() }
    }
    LaunchedEffect(planRequest, available) {
        if (planRequest > 0 && available == false) {
            send(prompts.last())
            onPlanHandled()
        }
    }
    LaunchedEffect(turns.size) {
        if (turns.isNotEmpty()) listState.scrollToItem(turns.size)
    }

    Column(Modifier.fillMaxSize().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp)) {
        Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween) {
            Text("AI 教练", color = Ink, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            TextButton(onClick = { if (available == true) local = false else check++ }) {
                Text(when (available) { true -> "切换在线教练"; false -> "本机回顾 · 重试联网"; null -> "本机回顾" })
            }
        }
        Text("当前使用本机规则汇总记录，未调用大模型。", color = Muted, fontSize = 12.sp)
        HorizontalDivider(color = Rule)
        LazyColumn(state = listState, modifier = Modifier.fillMaxWidth().weight(1f),
            contentPadding = PaddingValues(vertical = 12.dp),
            verticalArrangement = if (turns.isEmpty()) Arrangement.Center else Arrangement.spacedBy(14.dp)) {
            if (turns.isEmpty()) {
                item {
                    Column {
                        Text("今天想聊什么？", color = Ink, fontSize = 21.sp, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(12.dp))
                        prompts.forEach { prompt ->
                            OutlinedButton(onClick = { send(prompt) }) { Text(prompt, color = Ink) }
                        }
                    }
                }
            } else {
                itemsIndexed(turns) { _, turn ->
                    Column(Modifier.fillMaxWidth()) {
                        Box(Modifier.fillMaxWidth(.88f).align(Alignment.End), contentAlignment = Alignment.CenterEnd) {
                            Text(turn.question, Modifier.background(Wash, RoundedCornerShape(16.dp, 16.dp, 4.dp, 16.dp))
                                .padding(horizontal = 14.dp, vertical = 10.dp), color = Ink)
                        }
                        Spacer(Modifier.height(12.dp))
                        Text("AI 教练", color = Ink, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        Text(turn.answer, Modifier.padding(top = 4.dp), color = Ink, lineHeight = 23.sp)
                        turn.planGoal?.let { offeredGoal ->
                            val adopted = adoptedGoal == offeredGoal
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
                                OutlinedButton(onClick = {
                                    Toast.makeText(context, if (adopted) "已撤销采纳" else "已加入我的计划", Toast.LENGTH_SHORT).show()
                                    onAdopt(offeredGoal)
                                }) {
                                    Text(if (adopted) "撤销已采纳的计划" else "采纳${planTitle(offeredGoal)}计划", color = Ink)
                                }
                                TextButton(onClick = { onViewRecords(offeredGoal) }) {
                                    Text(if (offeredGoal == "维持体重") "查看体脂秤测量" else "查看对应记录")
                                }
                            }
                        }
                    }
                }
                item { Spacer(Modifier.height(1.dp)) }
            }
        }
        Row(Modifier.fillMaxWidth().background(Color.White, RoundedCornerShape(24.dp))
            .border(1.dp, Rule, RoundedCornerShape(24.dp)).padding(4.dp),
            verticalAlignment = Alignment.Bottom) {
            BasicTextField(value = draft, onValueChange = { if (it.text.length <= 1000) draft = it },
                modifier = Modifier.weight(1f).heightIn(min = 44.dp).onPreviewKeyEvent { key ->
                    if (key.key == Key.Enter && !key.isShiftPressed && draft.composition == null) {
                        if (key.type == KeyEventType.KeyUp) send(draft.text)
                        true
                    } else false
                }.semantics { contentDescription = "发给 AI 教练的消息" },
                maxLines = 4, textStyle = MaterialTheme.typography.bodyLarge.copy(color = Ink),
                cursorBrush = SolidColor(Ink), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { send(draft.text) }),
                decorationBox = { inner ->
                    Box(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), contentAlignment = Alignment.CenterStart) {
                        if (draft.text.isEmpty()) Text("询问本机记录…", color = Muted)
                        inner()
                    }
                })
            IconButton(onClick = { send(draft.text) }, enabled = draft.text.isNotBlank(),
                modifier = Modifier.size(44.dp).background(if (draft.text.isBlank()) Wash.copy(alpha = .5f) else Wash, CircleShape)) {
                Icon(Icons.Default.ArrowForward, contentDescription = "发送消息", modifier = Modifier.rotate(-90f),
                    tint = if (draft.text.isBlank()) Muted else Ink)
            }
        }
    }
}
