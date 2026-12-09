package dev.autohealth.app

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date

@Composable
internal fun LoginScreen(state: HealthState) {
    val vm = LocalHealth.current
    val message by vm.message.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    var server by rememberSaveable { mutableStateOf(state.origin) }
    var username by rememberSaveable { mutableStateOf(state.username) }
    var password by remember { mutableStateOf("") }
    Spacer(Modifier.height(40.dp))
    Heading("AutoHealth")
    Text("登录你的私人健康空间", color = Muted)
    Panel {
        if (state.origin.isEmpty()) {
            DraftTextField("服务器地址（https://）", server, { server = it }, keyboard = KeyboardType.Uri)
            DraftTextField("用户名", username, { username = it })
        } else {
            PairLine("服务器", state.origin)
            PairLine("用户名", state.username)
            Text("请重新登录，继续同步本机记录。", color = Muted)
        }
        OutlinedTextField(value = password, onValueChange = { password = it },
            label = { Text("密码") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
        if (message.isNotBlank()) Text(message, color = MaterialTheme.colorScheme.error)
        Button(onClick = { vm.login(server, username, password) }, modifier = Modifier.fillMaxWidth(),
            enabled = !busy && server.isNotBlank() && username.isNotBlank() && password.isNotEmpty()) {
            Text(if (busy) "登录中…" else "登录")
        }
    }
    Text("首次登录需要联网。请确认服务器地址属于你信任的服务，登录后将绑定该账号。之后可离线记录，联网后自动同步。", color = Muted)
}

@Composable
internal fun SyncSettings(state: HealthState) {
    val vm = LocalHealth.current
    val saveFile = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) {
        it?.let(vm::export)
    }
    Panel {
        SectionTitle("账号与同步")
        PairLine("账号", state.username)
        PairLine("服务器", state.origin)
        PairLine("上次同步", if (state.syncedAt == 0L) "尚未同步" else
            DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(state.syncedAt)))
        PairLine("待同步", "${state.pending} 条")
        if (state.error.isNotBlank()) Text(state.error, color = MaterialTheme.colorScheme.error)
        if (state.syncing) LinearProgressIndicator(Modifier.fillMaxWidth())
        else Primary("立即同步", vm::sync)
        Text("导出文件含明文健康数据，请妥善保管。导出范围仅含服务器已同步的记录。", color = Muted)
        TextButton(onClick = { saveFile.launch("AutoHealth-${java.time.LocalDate.now()}.json") }) {
            Text("导出服务器数据 · JSON")
        }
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
