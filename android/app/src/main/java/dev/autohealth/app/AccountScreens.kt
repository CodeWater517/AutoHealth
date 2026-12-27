package dev.autohealth.app

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date

@Composable
internal fun SyncSettings(state: HealthState) {
    val vm = LocalHealth.current
    val saveFile = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) {
        it?.let(vm::export)
    }
    Panel {
        SectionTitle("账号与同步")
        PairLine("账号", maskedAccount(state.username))
        PairLine("服务器", state.origin)
        PairLine("上次同步", if (state.syncedAt == 0L) "尚未同步" else
            DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(state.syncedAt)))
        PairLine("待同步", "${state.pending} 条")
        if (state.error.isNotBlank()) Text(state.error, color = MaterialTheme.colorScheme.error)
        if (state.syncing) LinearProgressIndicator(Modifier.fillMaxWidth())
        else Primary("立即同步", vm::sync)
        Text("导出文件包含已同步的明文健康数据。", color = Muted)
        TextButton(onClick = { saveFile.launch("AutoHealth-${java.time.LocalDate.now()}.json") }) {
            Text("导出服务器数据 · JSON")
        }
        InvitationControl()
        TrialButton()
        TextButton(onClick = vm::logout) { Text("退出登录并保留本机记录") }
    }
    state.rejected.forEach { row ->
        Panel {
            SectionTitle("服务器未接受此记录，请修改后重试")
            Text(describe(row, row.deleted, row.data))
        }
    }
    state.conflicts.forEach { row ->
        key(row.id) {
            Panel {
                SectionTitle("选择保留的版本")
                Text("本机", color = Muted)
                Text(describe(row, row.deleted, row.data))
                HorizontalDivider(color = Rule)
                Text("服务器 · 版本 ${row.version}", color = Muted)
                Text(describe(row, row.remoteDeleted, requireNotNull(row.remoteData)))
                Row {
                    TextButton(onClick = { vm.resolve(row, true) }) { Text("保留本机") }
                    TextButton(onClick = { vm.resolve(row, false) }) { Text("采用服务器") }
                }
            }
        }
    }
}

private fun describe(row: StoredRecord, deleted: Boolean, data: String): String {
    if (deleted) return "已删除"
    val json = JSONObject(data)
    val labels = mapOf("date" to "日期", "measuredTime" to "时间", "name" to "名称", "amount" to "数值",
        "notes" to "备注", "height_cm" to "身高", "birthday" to "生日", "gender" to "性别",
        "work_activity" to "工作活动", "goal" to "目标", "adopted_goal" to "已采纳", "meal" to "餐次",
        "sets" to "组数", "reps" to "次数", "duration" to "分钟", "distance" to "公里", "setDetails" to "每组明细")
    return json.keys().asSequence().filter { !json.isNull(it) && json.optString(it).isNotBlank() }
        .joinToString("\n") { "${labels[it] ?: it} · ${json.get(it)}" }.ifEmpty { row.kind }
}
