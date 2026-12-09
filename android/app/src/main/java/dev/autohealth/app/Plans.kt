package dev.autohealth.app

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

private fun planRows(text: String): JSONArray? {
    val rows = text.lines().filter(String::isNotBlank)
    if (rows.size !in 1..500) return null
    val result = JSONArray()
    for (line in rows) {
        val fields = line.split('，', ',').map { it.trim() }
        if (fields.size !in 3..4 || fields.first().length !in 1..200) return null
        val sets = fields[1].toIntOrNull()?.takeIf { it in 1..500 } ?: return null
        val reps = fields[2].toIntOrNull()?.takeIf { it in 1..10000 } ?: return null
        val weight = if (fields.size == 4) fields[3].toDoubleOrNull()?.takeIf { it in 0.0..1e9 } ?: return null else null
        result.put(JSONObject().put("name", fields.first()).put("sets", sets).put("reps", reps).put("weight", weight))
    }
    return result
}

@Composable
fun PlansPanel() {
    val vm = LocalHealth.current
    val state by vm.state.collectAsState()
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var base by rememberSaveable { mutableLongStateOf(0L) }
    var baseGoal by rememberSaveable { mutableStateOf("") }
    var title by rememberSaveable { mutableStateOf("") }
    var moves by rememberSaveable { mutableStateOf("") }
    Panel {
        CardTitle("我的训练计划", CardSymbol.Goal)
        val plans = state.records.filter { it.kind == "plan" }
        for (row in plans) {
            val plan = JSONObject(row.data)
            val active = plan.getString("status") == "active"
            val list = plan.getJSONArray("exercises")
            val lines = List(list.length()) { index ->
                val move = list.getJSONObject(index)
                val kg = if (move.isNull("weight")) "" else "，" + fmt(move.getDouble("weight"))
                "${move.getString("name")}，${move.getInt("sets")}，${move.getInt("reps")}$kg"
            }
            PairLine(plan.getString("title"), when (plan.getString("status")) {
                "active" -> "已采纳"
                "archived" -> "已归档"
                else -> "草稿"
            })
            for (line in lines) {
                val parts = line.split("，")
                Text("${parts[0]} · ${parts[1]} 组 × ${parts[2]} 次" + (parts.getOrNull(3)?.let { " · $it kg" } ?: ""), color = Muted)
            }
            Row {
                TextButton(onClick = { vm.saveDraft(row.id, "plan", plan.put("status", if (active) "archived" else "active"), row.version) }) {
                    Text(if (active) "归档" else "采纳")
                }
                TextButton(onClick = {
                    base = row.version
                    baseGoal = plan.getString("goal")
                    editing = row.id
                    title = plan.getString("title")
                    moves = lines.joinToString("\n")
                }) { Text("修改计划") }
            }
        }
        if (editing == null) TextButton(onClick = {
            base = 0L
            baseGoal = state.goal
            editing = UUID.randomUUID().toString()
            title = ""
            moves = ""
        }) { Text("新建训练计划") }
    }
    val id = editing ?: return
    EditorSheet({ editing = null }) {
        Heading("训练计划")
        DraftTextField("计划名称", title, { title = it.take(200) })
        OutlinedTextField(value = moves, onValueChange = { moves = it.take(12000) },
            modifier = Modifier.fillMaxWidth(), minLines = 4, label = { Text("动作，组数，次数，重量（可选）") },
            placeholder = { Text("杠铃卧推，3，10，60\n坐姿划船，3，12") })
        Text("每行填写一个动作，用逗号分隔。修改后保存为草稿，历史训练不受影响。", color = Muted)
        val rows = planRows(moves)
        Button(onClick = {
            vm.saveDraft(id, "plan", JSONObject().put("title", title.trim()).put("goal", baseGoal)
                .put("status", "draft").put("exercises", rows), base)
            editing = null
        }, enabled = rows != null && title.isNotBlank()) { Text("保存草稿") }
        TextButton(onClick = { editing = null }) { Text("取消") }
    }
}
