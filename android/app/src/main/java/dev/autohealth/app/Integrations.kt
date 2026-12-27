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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.work.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import org.json.JSONObject
import java.time.*
import java.util.concurrent.TimeUnit

internal const val disclosure = "手动预览后，只有勾选并确认的记录才会保存。另行授权并开启自动导入后，会在后台读取确认过的指标，自动保存测量与有氧记录。力量动作片段仍需手动核对。记录保存在本机，联网后同步到登录的私人服务器。不会写回 Health Connect。"

class PrivacyActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = healthColors) {
                Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.systemBarsPadding().verticalScroll(rememberScrollState()).padding(24.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        Text("AutoHealth 健康数据使用说明", style = MaterialTheme.typography.headlineSmall)
                        Text("可选数据包括${devicePermissions.keys.deviceLabels()}，用于展示个人记录和趋势。")
                        Text(disclosure)
                        Text("可以在 Health Connect 的应用权限中随时撤销授权。撤销后，已导入的数据仍保留。可在 AutoHealth 中删除记录并同步，历史版本与备份按私人服务器的保留策略处理。")
                        Text("每日提醒使用通知权限，可单独关闭。")
                        Button(onClick = { finish() }) { Text("返回") }
                    }
                }
            }
        }
    }
}

@Composable
fun IntegrationsPanel() {
    DeviceSettings()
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
        Text("对比近 7 天与此前 7 天的均值。每天取最后一次已同步的测量，跳过空缺日期。", color = Muted)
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
        Text("每天提醒一次，点时间可修改。", color = Muted)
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
