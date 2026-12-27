package dev.autohealth.app

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import androidx.health.connect.client.permission.HealthPermission
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private const val NO_PERMISSION = "请选择要导入的指标。距离和活动消耗需要运动权限。"
private const val FAILED = "操作未完成，请检查系统健康服务和可用空间后重试。"

@Composable
internal fun DeviceSettings() {
    val context = LocalContext.current
    val intake = LocalHealth.current.devices
    val status by intake.status.collectAsStateWithLifecycle(initialValue = DeviceStatus())
    val scope = rememberCoroutineScope()
    var access by remember { mutableStateOf<DeviceAccess?>(null) }
    var preview by remember { mutableStateOf<DevicePreview?>(null) }
    var confirm by remember { mutableStateOf<Set<String>?>(null) }
    var pending by rememberSaveable { mutableStateOf<Array<String>?>(null) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var expanded by rememberSaveable { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }

    LifecycleResumeEffect(Unit) {
        refresh++
        onPauseOrDispose { }
    }
    LaunchedEffect(refresh) {
        try {
            val current = intake.refreshAccess()
            access = current
            if (preview?.let { !current.permits(it.scope, false) } == true) {
                preview = null
                message = "授权已变化，请重新预览。"
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            access = DeviceAccess()
            message = FAILED
        }
    }
    fun perform(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        message = ""
        scope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (_: SecurityException) {
                preview = null
                message = "请检查 Health Connect 读取权限。"
                refresh++
            } catch (_: Exception) {
                message = FAILED
            } finally { busy = false }
        }
    }
    val request = rememberLauncherForActivityResult(PermissionController.createRequestPermissionResultContract()) { result ->
        val automatic = pending
        pending = null
        refresh++
        if (automatic != null) {
            if (HealthPermission.PERMISSION_READ_HEALTH_DATA_IN_BACKGROUND in result) {
                perform { intake.enable(automatic.toSet()) }
            } else message = "自动导入需要后台读取权限。"
        } else message = if (result.isEmpty()) "没有新增授权，可在系统中管理权限。" else "授权已更新。"
    }
    Panel {
        SectionTitle("手环、手表与体脂秤")
        Text("在设备配套应用中开启 Health Connect 同步。", color = Muted)
        val current = access
        when {
            current == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
            current.available -> {
                Text(if (current.readable.isEmpty()) NO_PERMISSION else "可读 · ${current.readable.deviceLabels()}",
                    color = Muted, style = MaterialTheme.typography.bodyMedium)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(enabled = !busy, onClick = {
                        perform {
                            pending = null
                            val missing = devicePermissions.keys - intake.refreshAccess().granted
                            if (missing.isEmpty()) message = "已授权全部指标。"
                            else request.launch(missing)
                        }
                    }) { Text("授权读取") }
                    Button(enabled = !busy && current.readable.isNotEmpty(), onClick = {
                        perform {
                            val response = intake.preview()
                            when {
                                response.choices.isNotEmpty() -> preview = response
                                response.partial -> message = "部分数据未能读取，请稍后重试。"
                                else -> message = "最近没有可导入或更新的记录。"
                            }
                        }
                    }) { Text("预览数据") }
                }
            }
            else -> {
                Text("请安装或更新 Health Connect。", color = Muted)
                TextButton(onClick = { message = ""; refresh++ }) { Text("重新检查") }
            }
        }
        if (current?.backgroundSupported == true || status.enabled) {
            HorizontalDivider(color = Rule)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("自动导入", Modifier.weight(1f))
                Switch(checked = status.enabled, enabled = !busy && (status.enabled || !current?.readable.isNullOrEmpty()),
                    modifier = Modifier.semantics { contentDescription = "自动导入设备数据" },
                    onCheckedChange = { enabled ->
                        if (enabled) confirm = current?.readable
                        else perform { intake.disable(); message = "自动导入已关闭" }
                    })
            }
            if (status.enabled) {
                Text("每小时 · ${status.scope.deviceLabels()}", color = Muted,
                    style = MaterialTheme.typography.bodyMedium)
                val at = status.lastRead?.let { Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault())
                    .format(DateTimeFormatter.ofPattern("MM-dd HH:mm")) }
                Text(if (at == null) "等待首次后台读取" else "上次读取 $at · 新增或更新 ${status.saved} 条", color = Muted)
                TextButton(enabled = !busy, onClick = {
                    status.token?.let { token -> perform { intake.collect(token) } }
                }) { Text("立即采集") }
            }
        }
        if (status.notice.isNotEmpty()) Text(status.notice, color = Muted)
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (message.isNotEmpty() && preview == null) Text(message, color = Muted)
        if (current?.available == true) {
            TextButton(onClick = {
                runCatching { context.startActivity(Intent(HealthConnectClient.ACTION_HEALTH_CONNECT_SETTINGS)) }
                    .onFailure { message = "请从系统设置打开 Health Connect。" }
            }) { Text("管理健康权限") }
        }
        TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "收起说明" else "读取范围与隐私") }
        if (expanded) {
            Text(disclosure, color = Muted)
            Text("按本机时区读取今天和此前 7 天。取每天最新测量，步数、日均心率和睡眠按自然日汇总，今天只算到读取时。自动导入会跳过疑似重复、已手改和已删除的记录。", color = Muted)
            Text("只读取已结束的运动。距离和活动消耗取自同一来源与时段。新增授权的指标需关闭再开启自动导入。", color = Muted)
        }
    }
    confirm?.let { accepted ->
        AlertDialog(onDismissRequest = { confirm = null }, title = { Text("开启自动导入？") },
            text = {
                Text("每小时从 Health Connect 读取今天和此前 7 天的${accepted.deviceLabels()}。测量和有氧记录自动保存到手机，联网后同步到私人服务器。",
                    Modifier.verticalScroll(rememberScrollState()))
            },
            confirmButton = {
                TextButton(onClick = {
                    confirm = null
                    perform {
                        if (intake.refreshAccess().backgroundGranted) intake.enable(accepted)
                        else {
                            pending = accepted.toTypedArray()
                            try {
                                request.launch(setOf(HealthPermission.PERMISSION_READ_HEALTH_DATA_IN_BACKGROUND))
                            } catch (e: Exception) {
                                pending = null
                                throw e
                            }
                        }
                    }
                }) { Text(if (access?.backgroundGranted == true) "开启" else "继续授权") }
            }, dismissButton = { TextButton(onClick = { confirm = null }) { Text("取消") } })
    }
    preview?.let { data ->
        DevicePreviewDialog(data, busy, message, { preview = null }) { ids ->
            perform {
                val count = intake.save(data, ids)
                preview = null
                message = "已新增或更新 $count 条记录。" +
                    if (count < ids.size) "部分记录已发生变化，请重新预览。" else ""
            }
        }
    }
}

@Composable
private fun DevicePreviewDialog(
    data: DevicePreview, busy: Boolean, error: String, close: () -> Unit, save: (Set<String>) -> Unit
) {
    var selected by remember(data) {
        mutableStateOf(data.choices.filter { it.automatic }.map { it.entry.id }.toSet())
    }
    AlertDialog(onDismissRequest = { if (!busy) close() }, title = { Text("选择要保存并同步的记录") },
        text = {
            LazyColumn(Modifier.heightIn(max = 390.dp)) {
                item {
                    Text("选中记录将保存到手机并同步到私人服务器。")
                    if (data.partial) Text("部分数据未能读取，可稍后重试。", color = Muted)
                    if (data.choices.any { it.isSegment }) Text("每个力量片段按一组计，负重待补。", color = Muted)
                }
                items(data.choices, key = { it.entry.id }) { candidate ->
                    val row = candidate.entry
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(row.id in selected, enabled = !busy,
                            modifier = Modifier.semantics { contentDescription = "选择${row.name} ${row.measurementLabel}" },
                            onCheckedChange = { selected = if (it) selected + row.id else selected - row.id })
                        Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
                            Text("${row.name} · ${row.valueLabel}")
                            Text(row.measurementLabel, style = MaterialTheme.typography.bodySmall)
                            row.burn?.let { Text("活动消耗 ${fmt(it)} kcal", color = Muted) }
                            candidate.previous?.let { Text("将更新原记录 · ${it.valueLabel}", color = Muted) }
                            if (candidate.possibleDuplicate) Text("可能与已有记录重复", color = Muted)
                        }
                    }
                }
            }
        }, confirmButton = {
            Column(horizontalAlignment = Alignment.End) {
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
                TextButton(enabled = selected.isNotEmpty() && !busy, onClick = { save(selected) }) {
                    Text("确认导入 ${selected.size} 条")
                }
            }
        }, dismissButton = { TextButton(onClick = close, enabled = !busy) { Text("取消") } })
}
