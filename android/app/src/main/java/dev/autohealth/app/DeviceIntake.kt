package dev.autohealth.app

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.*
import androidx.work.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID
import java.util.concurrent.TimeUnit

private const val TASK_NAME = "health-connect-import"
private const val TASK_TOKEN = "consent"
private const val PERMISSION_STOP = "读取权限已变化，自动导入已关闭。请重新确认授权。"
private const val RETRY = "暂时无法读取设备数据，稍后会自动重试。"

internal data class DeviceStatus(
    val token: String? = null, val owner: String? = null, val scope: Set<String> = emptySet(),
    val lastRead: Long? = null, val saved: Int = 0, val notice: String = ""
) {
    val enabled get() = token != null
}

internal data class DevicePreview(
    val account: Account, val scope: Set<String>, val choices: List<DeviceCandidate>, val partial: Boolean
)

private fun Account.ownerId(): String? = if (loggedIn && user.isNotBlank() && origin.isNotBlank())
    deviceId("account", "$origin|$user") else null

private val consentKey = stringPreferencesKey("device_consent")
private val ownerKey = stringPreferencesKey("device_account")
private val scopeKey = stringSetPreferencesKey("device_scope")
private val readKey = longPreferencesKey("device_last_read")
private val countKey = intPreferencesKey("device_count")
private val noticeKey = stringPreferencesKey("device_notice")

// Separate from the network sync job. Reading the on-device store also works offline.
internal suspend fun scheduleDeviceTask(manager: WorkManager, token: String?) {
    if (token == null) {
        manager.cancelUniqueWork(TASK_NAME)
        return
    }
    val request = PeriodicWorkRequestBuilder<DeviceImportWorker>(1, TimeUnit.HOURS)
        .setInputData(workDataOf(TASK_TOKEN to token))
        .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
        .build()
    manager.enqueueUniquePeriodicWork(TASK_NAME, ExistingPeriodicWorkPolicy.UPDATE, request).await()
}

class DeviceImportWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val token = inputData.getString(TASK_TOKEN) ?: return Result.failure()
        return try {
            if (HealthRepository.get(applicationContext).devices.collect(token)) Result.success() else Result.retry()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Result.retry()
        }
    }
}

internal class DeviceIntake(
    private val store: DataStore<Preferences>,
    private val account: Flow<Account>,
    private val dao: HealthDao,
    private val reader: DeviceReader,
    private val schedule: suspend (String?) -> Unit,
    private val sync: () -> Unit
) {
    val status = store.data.map { prefs ->
        DeviceStatus(prefs[consentKey], prefs[ownerKey], prefs[scopeKey].orEmpty(),
            prefs[readKey], prefs[countKey] ?: 0, prefs[noticeKey].orEmpty())
    }.distinctUntilChanged()

    private val gate = Mutex()
    private val scans = Mutex()

    private suspend fun stop(reason: String = "") {
        store.edit { prefs ->
            prefs.remove(consentKey)
            prefs.remove(scopeKey)
            prefs.remove(ownerKey)
            prefs[noticeKey] = reason
        }
        schedule(null)
    }

    suspend fun disable() = gate.withLock { stop() }

    suspend fun restore() = gate.withLock {
        val current = status.first()
        if (current.enabled) {
            if (current.owner == null || current.owner != account.first().ownerId()) stop()
            else try {
                schedule(current.token)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                stop("无法安排后台任务，请重新开启。")
            }
        }
    }

    suspend fun refreshAccess(): DeviceAccess = gate.withLock {
        val access = reader.access()
        val current = status.first()
        if (current.enabled && !access.permits(current.scope, true)) stop(PERMISSION_STOP)
        access
    }

    suspend fun enable(scope: Set<String>) = gate.withLock {
        val owner = requireNotNull(account.first().ownerId())
        if (!reader.access().permits(scope, true)) throw SecurityException()
        val token = UUID.randomUUID().toString()
        store.edit { prefs ->
            prefs[consentKey] = token
            prefs[scopeKey] = scope
            prefs[ownerKey] = owner
            prefs.remove(noticeKey)
            prefs.remove(readKey)
            prefs.remove(countKey)
        }
        try {
            schedule(token)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            stop("无法安排后台任务，请重新开启。")
            throw e
        }
    }

    suspend fun preview(): DevicePreview = withContext(Dispatchers.IO) {
        scans.withLock {
            val owner = account.first()
            if (!owner.loggedIn) throw SecurityException()
            val scope = reader.access().readable
            if (scope.isEmpty()) throw SecurityException()
            val batch = reader.read(scope, manual = true)
            if (owner != account.first() || !reader.access().permits(scope, false)) throw SecurityException()
            DevicePreview(owner, scope, dao.previewDeviceEntries(batch.entries), batch.partial)
        }
    }

    suspend fun save(preview: DevicePreview, selected: Set<String>): Int = gate.withLock {
        if (!preview.account.loggedIn || preview.account != account.first() ||
            !reader.access().permits(preview.scope, false)) throw SecurityException()
        val choices = preview.choices.filter { it.entry.id in selected }
        val count = dao.importDeviceEntries(choices.map { it.entry }, approved = choices)
        if (count > 0) sync()
        count
    }

    private suspend fun allowed(token: String): DeviceStatus? {
        val current = status.first()
        if (current.token != token) return null
        if (current.owner == null || current.owner != account.first().ownerId()) {
            stop()
            return null
        }
        if (!reader.access().permits(current.scope, true)) {
            stop(PERMISSION_STOP)
            return null
        }
        return current
    }

    // The scan may outlive a settings change. Check both consent generation and account
    // again at the commit boundary. A stop must not have to wait for a long sensor read.
    suspend fun collect(token: String): Boolean = withContext(Dispatchers.IO) {
        scans.withLock scan@{
            try {
                val config = gate.withLock { allowed(token) } ?: return@scan true
                val batch = reader.read(config.scope, manual = false)
                gate.withLock {
                    if (allowed(token) == null) return@scan true
                    val count = dao.importDeviceEntries(batch.entries)
                    if (count > 0) sync()
                    store.edit { prefs ->
                        if (!batch.partial || batch.entries.isNotEmpty()) {
                            prefs[readKey] = System.currentTimeMillis()
                            prefs[countKey] = count
                        }
                        if (batch.partial) prefs[noticeKey] = "部分数据未能读取，稍后会自动重试。"
                        else prefs.remove(noticeKey)
                    }
                    !batch.partial
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: SecurityException) {
                gate.withLock { if (status.first().token == token) stop(PERMISSION_STOP) }
                true
            } catch (_: Exception) {
                gate.withLock { if (status.first().token == token) store.edit { it[noticeKey] = RETRY } }
                false
            }
        }
    }
}
