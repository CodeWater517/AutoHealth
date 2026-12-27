package dev.autohealth.app

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.work.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

val LocalHealth = staticCompositionLocalOf<HealthViewModel> { error("缺少健康数据") }

data class HealthState(
    val loaded: Boolean = false,
    val trial: Boolean = false,
    val onboarding: Boolean = false,
    val loggedIn: Boolean = false,
    val origin: String = "",
    val username: String = "",
    val records: List<StoredRecord> = emptyList(),
    val deletedIds: Set<String> = emptySet(),
    val rejected: List<StoredRecord> = emptyList(),
    val entries: List<Entry> = emptyList(),
    val goal: String = "",
    val adoptedGoal: String? = null,
    val profile: Map<String, String> = profileKeys.associateWith { "" },
    val pending: Int = 0,
    val conflicts: List<StoredRecord> = emptyList(),
    val syncedAt: Long = 0,
    val syncing: Boolean = false,
    val error: String = ""
)

private fun projectState(account: Account, rows: List<StoredRecord>, checkpoint: Checkpoint? = null,
                         running: Boolean = false, syncError: String = "", trial: Boolean = false): HealthState {
    val state = HealthState(loaded = true, loggedIn = account.loggedIn, origin = account.origin, username = account.user,
        trial = trial, onboarding = account.onboarding)
    if (!account.loggedIn) return state
    val records = rows.filterNot { it.deleted }
    fun singleton(id: String) = records.firstOrNull { it.id == id }?.let { JSONObject(it.data) } ?: JSONObject()
    val profile = singleton(PROFILE_ID)
    val goal = singleton(GOAL_ID)
    val entries = records.filter { row -> Kind.entries.any { it.wireName == row.kind } }
        .map { readEntry(it.id, it.kind, JSONObject(it.data)) }.sortedByDescending { it.date }
    return state.copy(records = records, entries = entries,
        deletedIds = rows.filter { it.deleted }.map { it.id }.toSet(),
        rejected = rows.filter { it.rejected },
        profile = profileKeys.associateWith { profile.optString(it, "") },
        goal = goal.optString("goal", ""),
        adoptedGoal = if (goal.isNull("adopted_goal")) null else goal.getString("adopted_goal"),
        pending = rows.count { it.dirty }, conflicts = rows.filter { it.remoteData != null },
        syncedAt = checkpoint?.syncedAt ?: 0, syncing = running, error = syncError)
}

internal class HealthRepository private constructor(app: Context) {
    companion object {
        @Volatile private var instance: HealthRepository? = null
        fun get(context: Context): HealthRepository = instance ?: synchronized(this) {
            instance ?: HealthRepository(context.applicationContext).also { instance = it }
        }
    }
    val api = HealthApi(app)
    val dao = Room.databaseBuilder(app, HealthDatabase::class.java, "health.db")
        .addMigrations(HealthDatabase.migration1To2, HealthDatabase.migration2To3).build().dao()
    private val manager = WorkManager.getInstance(app)
    private val preferences = app.healthPreferences
    private val mutex = Mutex()
    private val syncing = MutableStateFlow(false)
    private val error = stringPreferencesKey("sync_error")
    private val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
    val devices = DeviceIntake(preferences, api.account, dao, HealthConnectSource(app),
        { token -> scheduleDeviceTask(manager, token) }, ::sync)

    val state = combine(api.account.distinctUntilChanged(), dao.observe(), dao.clock(), syncing,
        preferences.data.map { it[error].orEmpty() }.distinctUntilChanged()) {
            account, rows, checkpoint, running, syncError ->
        projectState(account, rows, checkpoint, running, syncError)
    }.flowOn(Dispatchers.Default)

    fun schedule() {
        manager.enqueueUniquePeriodicWork("health-periodic", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<HealthSyncWorker>(6, TimeUnit.HOURS).setConstraints(constraints).build())
        sync()
    }

    fun sync() {
        manager.enqueueUniqueWork("health-sync", ExistingWorkPolicy.APPEND_OR_REPLACE,
            OneTimeWorkRequestBuilder<HealthSyncWorker>().setConstraints(constraints).build())
    }

    suspend fun logout(): Boolean {
        devices.disable()
        manager.cancelUniqueWork("health-periodic")
        manager.cancelUniqueWork("health-sync")
        return api.logout()
    }

    suspend fun exchange() = mutex.withLock {
        if (!api.account.first().loggedIn) return@withLock
        syncing.value = true
        try {
            var recovered = false
            while (true) {
                val batch = dao.prepare()
                val page = try {
                    api.request("sync", batch.json())
                } catch (e: ApiError) {
                    if (e.code == 409 && !recovered && (batch.cursor > 0 || batch.cursorKey != null)) {
                        val snapshot = api.request("export", null)
                        val rewritten = e.historyChanged && batch.cursorKey != null &&
                            snapshot.cursorKey()?.let { it != batch.cursorKey } == true
                        if (snapshot.getLong("cursor") >= batch.cursor && !rewritten) throw e
                        recovered = true
                        dao.recover(snapshot)
                        continue
                    }
                    if (e.code != 422 || batch.operations.isEmpty()) throw e
                    dao.reject(batch)
                    continue
                }
                if (!dao.applyPage(batch, page)) break
            }
            preferences.edit { it.remove(error) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            preferences.edit { it[error] = when (e) {
                is ApiError -> "服务器拒绝同步（${e.code}），请检查记录或重新登录"
                else -> "同步中断，已保留本机记录，将自动重试"
            } }
            throw e
        } finally {
            syncing.value = false
        }
    }
}

class HealthSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = try {
        HealthRepository.get(applicationContext).exchange()
        Result.success()
    } catch (e: CancellationException) {
        throw e
    } catch (e: ApiError) {
        if (e.code in 400..499 && e.code != 429) Result.failure() else Result.retry()
    } catch (_: Exception) {
        Result.retry()
    }
}

class HealthViewModel @JvmOverloads constructor(app: Application, private val trialDb: HealthDatabase? = null) : AndroidViewModel(app) {
    val trial = trialDb != null
    private val repo by lazy {
        check(!trial)
        HealthRepository.get(app)
    }
    private val dao = trialDb?.dao() ?: repo.dao
    private val trialSetup = MutableStateFlow(true)
    internal val devices get() = repo.devices
    private val sessions = if (trial) combine(dao.observe(), trialSetup) { rows, setup ->
        projectState(Account(user = "测试账号", loggedIn = true, onboarding = setup), rows, trial = true)
    } else repo.state
    val state = sessions.stateIn(viewModelScope, SharingStarted.Eagerly, HealthState())
    override fun onCleared() { trialDb?.close() }
    val message = MutableStateFlow("")
    val busy = MutableStateFlow(false)

    init {
        if (!trial) viewModelScope.launch {
            repo.api.account.map { it.copy(onboarding = false) }.distinctUntilChanged().collect {
                if (it.loggedIn) {
                    repo.schedule()
                    repo.devices.restore()
                } else if (repo.devices.status.first().enabled) repo.devices.disable()
            }
        }
    }

    fun login(server: String, user: String, password: String, invitation: String? = null) {
        if (busy.value) return
        busy.value = true
        message.value = ""
        viewModelScope.launch {
            try {
                repo.api.login(server, user.trim(), password, invitation)
            } catch (e: ApiError) {
                message.value = when (e.code) {
                    401 -> "账号或密码不正确"
                    403 -> "邀请码无效或已过期，请联系管理员"
                    409 -> "该手机号已注册，请直接登录"
                    422 -> "请检查手机号、密码和邀请码"
                    429 -> "登录过于频繁，请稍后再试"
                    else -> "请求失败（${e.code}）"
                }
            } catch (_: IllegalArgumentException) {
                message.value = "请填写 HTTPS 服务器地址，不含路径"
            } catch (_: Exception) {
                message.value = if (invitation == null) "无法登录，请检查网络和服务器地址" else "未能确认注册结果，请检查网络后尝试登录"
            } finally {
                busy.value = false
            }
        }
    }

    fun finishSetup(name: String = "", height: String = "", weight: Double? = null, goal: String = "") {
        if (!busy.compareAndSet(false, true)) return
        viewModelScope.launch {
            try {
                dao.createProfile(name.trim(), height, weight, goal)
                if (trial) trialSetup.value = false else {
                    repo.api.finishSetup()
                    repo.sync()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                message.value = "未能完成设置，请重试"
            } finally {
                busy.value = false
            }
        }
    }

    fun logout() {
        viewModelScope.launch {
            message.value = if (repo.logout()) "" else "已退出本机，网络异常，未能确认服务器会话失效"
        }
    }

    fun sync() { if (!trial) repo.sync() }
    suspend fun request(path: String, data: JSONObject? = null): JSONObject = repo.api.request(path, data)
    suspend fun stream(path: String, data: JSONObject, onDelta: (String) -> Unit): JSONObject =
        repo.api.stream(path, data, onDelta)

    private fun write(after: () -> Unit = {}, block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                block()
                sync()
                after()
            } catch (e: CancellationException) {
                throw e
            } catch (_: RecordChangedException) {
                message.value = "原记录已变化或存在同步冲突，请重新核对后再保存。"
            } catch (_: Exception) {
                message.value = "保存失败，请检查剩余空间或刷新记录后重试"
            }
        }
    }

    fun save(id: String, kind: String, data: JSONObject) {
        val json = data.toString()
        write { dao.edit(id, kind, json, false) }
    }

    fun saveEntry(entry: Entry) = save(entry.id, entry.kind.wireName, entry.toData())
    fun saveDraft(id: String, kind: String, data: JSONObject, expectedVersion: Long) {
        val json = data.toString()
        write { dao.editDraft(id, kind, json, false, expectedVersion) }
    }
    fun persistEntry(entry: Entry, version: Long, original: Entry?, after: () -> Unit) = write(after) {
        dao.editDraft(entry.id, entry.kind.wireName, entry.toData().toString(), false, version, original)
    }
    fun delete(id: String) = write { dao.edit(id, null, "{}", true) }
    fun deleteDraft(id: String, version: Long) = write { dao.editDraft(id, null, "{}", true, version) }
    fun resolve(row: StoredRecord, keepLocal: Boolean) = write { dao.resolve(row, keepLocal) }
    fun saveGoal(goal: String, adopted: String?, version: Long) = saveDraft(GOAL_ID, "goal",
        JSONObject().put("goal", goal).put("adopted_goal", adopted ?: JSONObject.NULL), version)

    fun export(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val data = request("export")
                val output = getApplication<Application>().contentResolver.openOutputStream(uri, "wt") ?: throw IOException()
                output.bufferedWriter().use { it.write(data.toString(2)) }
                message.value = "已导出服务器数据"
            } catch (_: Exception) {
                message.value = "导出失败，请检查网络和文件权限"
            }
        }
    }
}
