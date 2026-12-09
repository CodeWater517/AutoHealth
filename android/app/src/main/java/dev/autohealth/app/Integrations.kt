package dev.autohealth.app

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.TimePickerDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.ui.unit.dp
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.*
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.request.AggregateRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.work.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import org.json.JSONObject
import java.time.*
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.reflect.KClass

private const val disclosure = "只有点按预览时，才会读取你授权的健康数据。勾选并确认后，记录会保存在本机，并在联网后同步到你登录的私人服务器。不会在后台读取健康数据，也不会写回 Health Connect。"
private const val supported = "体重、体脂率、日均心率、静息心率、血氧饱和度、心率变异性、步数和睡眠时长"

class PrivacyActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.systemBarsPadding().verticalScroll(rememberScrollState()).padding(24.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        Text("AutoHealth 健康数据使用说明", style = MaterialTheme.typography.headlineSmall)
                        Text("可选数据包括$supported，用于展示个人记录和趋势。")
                        Text(disclosure)
                        Text("可以在 Health Connect 的应用权限中随时撤销授权。撤销后，已导入的数据仍保留。可在 AutoHealth 中删除记录并同步，历史版本与备份按私人服务器的保留策略处理。")
                        Text("本机提醒仅使用通知权限，可以单独关闭。")
                        Button(onClick = { finish() }) { Text("返回") }
                    }
                }
            }
        }
    }
}

private val readPermissions = setOf(
    WeightRecord::class, BodyFatRecord::class, RestingHeartRateRecord::class,
    OxygenSaturationRecord::class, HeartRateVariabilityRmssdRecord::class,
    StepsRecord::class, SleepSessionRecord::class, HeartRateRecord::class
).map { HealthPermission.getReadPermission(it) }.toSet()

private suspend fun recentHealth(client: HealthConnectClient, granted: Set<String>): List<Entry> {
    val zone = ZoneId.systemDefault()
    val now = Instant.now()
    val today = now.atZone(zone).toLocalDate()
    val start = today.minusDays(7)
    val window = TimeRangeFilter.between(start.atStartOfDay(zone).toInstant(), now)
    val output = mutableListOf<Entry>()
    fun allowed(type: KClass<out Record>) = HealthPermission.getReadPermission(type) in granted
    fun add(metric: String, value: Double, day: LocalDate, key: String, time: LocalTime? = null) {
        if (!value.isFinite() || value < 0) return
        output += Entry(
            id = UUID.nameUUIDFromBytes("HealthConnect|$metric|$key".toByteArray()).toString(),
            kind = Kind.Health, date = day, amount = value, measure = metric, name = if (metric == "心率") "日均心率" else metric,
            timezone = zone.id, measuredTime = time, source = "Health Connect"
        )
    }
    // Bound the preview even when a wearable writes a sample every few seconds.
    suspend fun <T : Record> latest(type: KClass<T>, metric: String, sample: (T) -> Pair<Instant, Double>) {
        if (!allowed(type)) return
        val days = mutableMapOf<LocalDate, T>()
        var token: String? = null
        do {
            val page = client.readRecords(ReadRecordsRequest(type, timeRangeFilter = window,
                ascendingOrder = false, pageToken = token))
            for (record in page.records) {
                val day = sample(record).first.atZone(zone).toLocalDate()
                days.putIfAbsent(day, record)
            }
            token = page.pageToken
        } while (token != null && days.size < 8)
        for ((day, record) in days) {
            val (instant, value) = sample(record)
            add(metric, value, day, record.metadata.id, instant.atZone(zone).toLocalTime().withSecond(0).withNano(0))
        }
    }
    latest(WeightRecord::class, "体重") { it.time to it.weight.inKilograms }
    latest(BodyFatRecord::class, "体脂率") { it.time to it.percentage.value }
    latest(RestingHeartRateRecord::class, "静息心率") { it.time to it.beatsPerMinute.toDouble() }
    latest(OxygenSaturationRecord::class, "血氧饱和度") { it.time to it.percentage.value }
    latest(HeartRateVariabilityRmssdRecord::class, "心率变异性") { it.time to it.heartRateVariabilityMillis }
    val steps = StepsRecord.COUNT_TOTAL
    val sleep = SleepSessionRecord.SLEEP_DURATION_TOTAL
    val heart = HeartRateRecord.BPM_AVG
    val metrics = setOfNotNull(heart.takeIf { allowed(HeartRateRecord::class) },
        steps.takeIf { allowed(StepsRecord::class) },
        sleep.takeIf { allowed(SleepSessionRecord::class) })
    // Only completed calendar days. Health Connect applies the user's source priorities.
    if (metrics.isNotEmpty()) for (i in 1L..7L) {
        val day = today.minusDays(i)
        val range = TimeRangeFilter.between(day.atStartOfDay(zone).toInstant(),
            day.plusDays(1).atStartOfDay(zone).toInstant())
        val totals = client.aggregate(AggregateRequest(metrics = metrics, timeRangeFilter = range))
        totals[heart]?.takeIf { it > 0 }?.let { add("心率", it.toDouble(), day, day.toString()) }
        totals[steps]?.let { add("步数", it.toDouble(), day, day.toString()) }
        totals[sleep]?.let {
            val hours = kotlin.math.round(it.toMillis() / 36000.0) / 100
            if (hours <= 24) add("睡眠时长", hours, day, day.toString())
        }
    }
    return output.distinctBy { it.id }.sortedWith(healthMeasurementOrder)
}

@Composable
fun IntegrationsPanel() {
    val context = LocalContext.current
    val vm = LocalHealth.current
    val state by vm.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var preview by remember { mutableStateOf(emptyList<Entry>()) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    val request = rememberLauncherForActivityResult(PermissionController.createRequestPermissionResultContract()) {
        message = if (it.isEmpty()) "没有新增授权，可在系统设置中管理权限。" else "授权已更新，请点按预览。"
    }
    fun perform(action: suspend () -> Unit) {
        busy = true
        message = ""
        scope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (_: SecurityException) {
                message = "请检查 Health Connect 读取权限。"
            } catch (_: Exception) {
                message = "操作未完成，请检查系统健康服务和可用空间后重试。"
            } finally { busy = false }
        }
    }
    Panel {
        SectionTitle("手环与体脂秤")
        Text("先在设备配套应用中开启向 Health Connect 写入，再同步设备。仅支持能向该服务分享数据的设备。", color = Muted)
        Text("可读取$supported。$disclosure", color = Muted)
        if (HealthConnectClient.getSdkStatus(context) == HealthConnectClient.SDK_AVAILABLE) {
            Text("按本机时区预览今天及此前 7 天每天最新测量，日均心率、步数与睡眠只取此前 7 个完整自然日。已导入或已删除的记录会跳过。", color = Muted)
            Row {
                TextButton(enabled = !busy, onClick = {
                    perform {
                        val granted = HealthConnectClient.getOrCreate(context).permissionController.getGrantedPermissions()
                        val missing = readPermissions - granted
                        if (missing.isEmpty()) message = "读取权限已全部授予。" else request.launch(missing)
                    }
                }) { Text("授权读取") }
                Button(enabled = !busy, onClick = {
                    perform {
                        val client = HealthConnectClient.getOrCreate(context)
                        val granted = client.permissionController.getGrantedPermissions().intersect(readPermissions)
                        if (granted.isEmpty()) {
                            message = "请先授权需要导入的指标。"
                        } else {
                            val existing = state.entries.map { it.id }.toSet() + state.deletedIds
                            preview = recentHealth(client, granted).filterNot { it.id in existing }
                            if (preview.isEmpty()) message = "已授权的指标没有待导入的新记录。"
                        }
                    }
                }) { Text("预览数据") }
            }
            TextButton(onClick = {
                runCatching { context.startActivity(Intent(HealthConnectClient.ACTION_HEALTH_CONNECT_SETTINGS)) }
                    .onFailure { message = "请从系统设置打开 Health Connect。" }
            }) { Text("管理健康权限") }
        } else {
            Text("当前设备的 Health Connect 不可用。请检查系统更新或安装、更新健康连接服务，仍可手动记录。")
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (message.isNotEmpty()) Text(message)
    }
    if (preview.isNotEmpty()) {
        var selected by remember(preview) { mutableStateOf(preview.map { it.id }.toSet()) }
        AlertDialog(onDismissRequest = { preview = emptyList() }, title = { Text("选择要保存并同步的记录") },
            text = {
                LazyColumn(Modifier.heightIn(max = 390.dp)) {
                    items(preview, key = { it.id }) { row ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(row.id in selected, onCheckedChange = {
                                selected = if (it) selected + row.id else selected - row.id
                            })
                            Column {
                                Text("${row.name} · ${row.valueLabel}")
                                Text(row.measurementLabel, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }, confirmButton = {
                TextButton(enabled = selected.isNotEmpty() && !busy, onClick = {
                    val batch = preview.filter { it.id in selected }
                    preview = emptyList()
                    perform { message = "已导入 ${vm.importEntries(batch)} 条新记录。" }
                }) { Text("确认导入 ${selected.size} 条") }
            }, dismissButton = { TextButton(onClick = { preview = emptyList() }) { Text("取消") } })
    }
    RecoveryPanel()
    ReminderSettings()
}

@Composable
private fun RecoveryPanel() {
    val vm = LocalHealth.current
    val scope = rememberCoroutineScope()
    var response by remember { mutableStateOf<JSONObject?>(null) }
    var loading by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    Panel {
        SectionTitle("恢复趋势")
        Text("对比最近 7 天和此前 7 天。仅使用已同步的每日最后一次测量，缺少记录的日期不参与平均。", color = Muted)
        response?.let { data ->
            Text("截至 ${data.optString("end")} · 近 7 天均值 / 此前均值", color = Muted)
            val stats = data.optJSONObject("recovery")
            for (metric in listOf("静息心率", "心率变异性", "睡眠时长")) {
                val row = stats?.optJSONObject(metric)
                fun value(key: String): String {
                    val number = row?.optDouble(key) ?: Double.NaN
                    if (!number.isFinite()) return "—"
                    val rounded = kotlin.math.round(number * 100) / 100
                    return (if (key == "delta" && rounded > 0) "+" else "") + fmt(rounded)
                }
                HorizontalDivider(color = Rule)
                PairLine("$metric · ${measures[metric]}", "${value("mean_7d")} / ${value("previous_mean_7d")}")
                Text("有记录 ${row?.optInt("days") ?: 0} 天 / ${row?.optInt("previous_days") ?: 0} 天　均值变化 ${value("delta")}",
                    color = Muted, style = MaterialTheme.typography.bodySmall)
            }
        }
        if (failed) Text("未能更新趋势，请检查登录状态和网络连接。", color = MaterialTheme.colorScheme.error)
        TextButton(enabled = !loading, onClick = {
            loading = true
            failed = false
            scope.launch {
                try {
                    response = vm.request("analytics").also { it.getJSONObject("recovery") }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    failed = true
                } finally { loading = false }
            }
        }) { Text(if (loading) "读取中…" else if (response == null) "查看恢复趋势" else "更新趋势") }
    }
}

private const val reminders = "daily-reminders"
private enum class Reminder(val label: String, val defaultHour: Int) {
    WEIGHT("记录体重", 8), FOOD("记录饮食", 12), TRAINING("记录训练", 19);
    val key get() = "autohealth-reminder-$name"
}

private fun Context.canNotify(): Boolean {
    val manager = getSystemService(NotificationManager::class.java)
    return manager.areNotificationsEnabled() &&
        manager.getNotificationChannel(reminders)?.importance != NotificationManager.IMPORTANCE_NONE
}

private fun scheduleReminder(context: Context, reminder: Reminder, time: LocalTime?) {
    val work = WorkManager.getInstance(context)
    val prefs = context.getSharedPreferences(reminders, Context.MODE_PRIVATE)
    prefs.edit().putString(reminder.key, time?.toString()).apply()
    if (time == null) {
        work.cancelUniqueWork(reminder.key)
        context.getSystemService(NotificationManager::class.java).cancel(reminder.ordinal)
        return
    }
    val now = ZonedDateTime.now()
    val today = now.with(time)
    val next = if (today.isAfter(now)) today else today.plusDays(1)
    val request = PeriodicWorkRequestBuilder<ReminderWorker>(24, TimeUnit.HOURS)
        .setInputData(workDataOf("type" to reminder.name, "time" to time.toString()))
        .setInitialDelay(Duration.between(now, next).toMillis(), TimeUnit.MILLISECONDS)
        .build()
    work.enqueueUniquePeriodicWork(reminder.key, ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE, request)
}

class ReminderWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val context = applicationContext
        val reminder = Reminder.entries.find { it.name == inputData.getString("type") } ?: return Result.failure()
        val saved = context.getSharedPreferences(reminders, Context.MODE_PRIVATE).getString(reminder.key, null)
        if (saved == null || saved != inputData.getString("time") || !context.canNotify()) return Result.success()
        if (!HealthRepository.get(context).api.account.first().loggedIn) return Result.success()
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(reminders, "每日记录", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = Notification.Builder(context, reminders)
            .setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setContentTitle("AutoHealth").setContentText(reminder.label)
            .setContentIntent(open).setAutoCancel(true).build()
        try {
            manager.notify(reminder.ordinal, notification)
        } catch (_: SecurityException) {
            // Permission may be revoked between the check and notification delivery.
        }
        return Result.success()
    }
}

@Composable
private fun ReminderSettings() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences(reminders, Context.MODE_PRIVATE) }
    val times = remember { mutableStateMapOf<Reminder, LocalTime>().apply {
        for (item in Reminder.entries) prefs.getString(item.key, null)?.let { put(item, LocalTime.parse(it)) }
    } }
    var pending by rememberSaveable { mutableStateOf<String?>(null) }
    var blocked by remember { mutableStateOf(!context.canNotify()) }
    fun update(item: Reminder, time: LocalTime?) {
        scheduleReminder(context, item, time)
        if (time == null) times.remove(item) else times[item] = time
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        val item = Reminder.entries.find { it.name == pending }
        pending = null
        blocked = !allowed || !context.canNotify()
        if (!blocked && item != null) update(item, LocalTime.of(item.defaultHour, 0))
    }
    val settings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        blocked = !context.canNotify()
    }
    Panel {
        SectionTitle("本机提醒")
        Text("每天提醒一次，点时间即可修改。系统节电可能延迟通知，跨时区后请重新选择时间。", color = Muted)
        for (item in Reminder.entries) {
            val time = times[item]
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(item.label, Modifier.weight(1f))
                if (time != null) TextButton(onClick = {
                    TimePickerDialog(context, { _, hour, minute -> update(item, LocalTime.of(hour, minute)) },
                        time.hour, time.minute, true).show()
                }) { Text(time.format(measurementTimeFormat)) }
                Switch(checked = time != null, onCheckedChange = { enabled ->
                    when {
                        !enabled -> update(item, null)
                        Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                            != PackageManager.PERMISSION_GRANTED -> {
                            pending = item.name
                            permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                        context.canNotify() -> {
                            blocked = false
                            update(item, LocalTime.of(item.defaultHour, 0))
                        }
                        else -> blocked = true
                    }
                })
            }
        }
        if (blocked) TextButton(onClick = {
            settings.launch(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
        }) { Text("系统通知未开启 · 前往设置") }
    }
}
