package dev.autohealth.app

import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

const val PROFILE_ID = "00000000-0000-4000-8000-000000000001"
const val GOAL_ID = "00000000-0000-4000-8000-000000000002"

class RecordChangedException : IllegalStateException()

@Entity
data class StoredRecord(
    @PrimaryKey val id: String,
    val kind: String,
    val data: String,
    val version: Long,
    val deleted: Boolean,
    val dirty: Boolean,
    val remoteData: String? = null,
    val remoteDeleted: Boolean = false,
    val rejected: Boolean = false
) {
    fun freeze() = Outbox(id, UUID.randomUUID().toString(), kind, version, deleted, data)

    // A write made while the HTTP call was in flight must survive its acknowledgement.
    fun acknowledge(sent: Outbox, remote: StoredRecord, conflict: Boolean): StoredRecord {
        require(remote.id == id && remote.kind == kind)
        if (conflict) return copy(version = remote.version, remoteData = remote.data, remoteDeleted = remote.deleted)
        return if (sent.data == data && sent.deleted == deleted) remote else copy(version = remote.version)
    }

    fun merge(remote: StoredRecord): StoredRecord = when {
        remote.version <= version -> this
        dirty -> copy(version = remote.version, remoteData = remote.data, remoteDeleted = remote.deleted)
        else -> remote
    }

    fun resolve(keepLocal: Boolean): StoredRecord {
        val server = requireNotNull(remoteData)
        return copy(data = if (keepLocal) data else server, deleted = if (keepLocal) deleted else remoteDeleted,
            dirty = keepLocal, remoteData = null, remoteDeleted = false, rejected = false)
    }
}

// Exactly one immutable operation per record, with any newer edits retained in StoredRecord.
@Entity
data class Outbox(
    @PrimaryKey val id: String, val opId: String, val kind: String, val base: Long,
    val deleted: Boolean, val data: String
) {
    fun json(): JSONObject = JSONObject().put("op_id", opId).put("id", id).put("kind", kind)
        .put("base_version", base).put("deleted", deleted).put("data", JSONObject(data))
}

@Entity
data class Checkpoint(
    @PrimaryKey val singleton: Int = 1,
    val cursor: Long,
    val syncedAt: Long,
    val cursorKey: String? = null
)

internal fun JSONObject.cursorKey(): String? {
    if (isNull("cursor_key")) return null
    return getString("cursor_key").also { require(it.matches(Regex("[a-fA-F0-9]{64}"))) }
}

private fun JSONObject.record() = StoredRecord(getString("id"), getString("kind"),
    getJSONObject("data").toString(), getLong("version"), getBoolean("deleted"), false)

data class Batch(val cursor: Long, val operations: List<Outbox>, val cursorKey: String? = null) {
    fun json(): JSONObject = JSONObject().put("cursor", cursor).put("cursor_key", cursorKey).put("mutations", JSONArray().apply {
        operations.forEach { put(it.json()) }
    })
}

@Dao
abstract class HealthDao {
    @Query("SELECT * FROM StoredRecord ORDER BY rowid DESC") abstract fun observe(): Flow<List<StoredRecord>>
    @Query("SELECT * FROM StoredRecord") abstract suspend fun allRows(): List<StoredRecord>
    @Query("SELECT * FROM Checkpoint LIMIT 1") abstract fun clock(): Flow<Checkpoint?>
    @Query("SELECT * FROM Checkpoint LIMIT 1") abstract suspend fun checkpoint(): Checkpoint?
    @Query("SELECT * FROM StoredRecord WHERE id=:id") abstract suspend fun read(id: String): StoredRecord?
    @Query("SELECT * FROM StoredRecord WHERE dirty AND NOT rejected AND remoteData IS NULL ORDER BY rowid LIMIT 100")
    abstract suspend fun pending(): List<StoredRecord>
    @Query("SELECT * FROM Outbox ORDER BY rowid") abstract suspend fun frozen(): List<Outbox>
    @Insert abstract suspend fun enqueue(op: Outbox)
    @Query("DELETE FROM Outbox WHERE opId=:opId") abstract suspend fun ack(opId: String)
    @Upsert abstract suspend fun put(record: StoredRecord)
    @Upsert abstract suspend fun put(checkpoint: Checkpoint)
    @Upsert abstract suspend fun rememberDevice(snapshot: DeviceSnapshot)
    @Query("SELECT * FROM DeviceSnapshot WHERE id=:id") abstract suspend fun deviceSnapshot(id: String): DeviceSnapshot?
    @Query("DELETE FROM DeviceSnapshot WHERE id=:id") abstract suspend fun forgetDevice(id: String)
    // Search just the months touched by an eight-day scan, including on old SQLite without JSON1.
    @Query("SELECT * FROM StoredRecord WHERE kind IN ('health','workout') AND NOT deleted AND (data LIKE :startMonth OR data LIKE :endMonth)")
    abstract suspend fun devicePeers(startMonth: String, endMonth: String): List<StoredRecord>

    // Never replace records that arrived on another device during onboarding.
    @Transaction
    open suspend fun createProfile(name: String, height: String, weight: Double?, goal: String) {
        if ((name.isNotEmpty() || height.isNotEmpty()) && read(PROFILE_ID) == null) {
            val data = JSONObject(profileKeys.associateWith { "" }).put("name", name).put("height_cm", height)
            edit(PROFILE_ID, "profile", data.toString(), false)
        }
        if (goal.isNotEmpty() && read(GOAL_ID) == null) {
            edit(GOAL_ID, "goal", JSONObject().put("goal", goal).toString(), false)
        }
        if (weight != null) {
            val entry = Entry(kind = Kind.Health, name = "体重", date = java.time.LocalDate.now(), amount = weight)
            edit(entry.id, entry.kind.wireName, entry.toData().toString(), false)
        }
    }

    @Transaction
    open suspend fun edit(id: String, kind: String?, data: String, deleted: Boolean) {
        val old = read(id)
        if (old != null) {
            require(kind == null || kind == old.kind)
            forgetDevice(id)
            put(old.copy(data = data, deleted = deleted, dirty = true, rejected = false))
        } else if (!deleted) {
            put(StoredRecord(id, requireNotNull(kind), data, 0, false, true))
        }
    }

    @Transaction
    open suspend fun editDraft(
        id: String, kind: String?, data: String, deleted: Boolean, expectedVersion: Long, original: Entry? = null
    ) {
        val current = read(id)
        if (original != null) {
            // A background device refresh can change a dirty row without changing its
            // server version. Compare what was shown inside the same write transaction.
            if (current == null || current.deleted || current.remoteData != null ||
                current.kind != original.kind.wireName ||
                readEntry(current.id, current.kind, JSONObject(current.data)) != original) {
                throw RecordChangedException()
            }
            // An acknowledgement alone can advance the version with identical contents.
            edit(id, kind, data, deleted)
        } else if (current != null && current.version != expectedVersion && !current.dirty) {
            forgetDevice(id)
            put(current.copy(data = data, deleted = deleted, dirty = true,
                remoteData = current.data, remoteDeleted = current.deleted))
        } else {
            edit(id, kind, data, deleted)
        }
    }

    // A restored backup can roll the server's cursor back. Compare a consistent
    // snapshot before accepting a new cursor. Never silently discard newer local data.
    @Transaction
    open suspend fun recover(snapshot: JSONObject) {
        val cursor = snapshot.getLong("cursor")
        val old = requireNotNull(checkpoint())
        val key = snapshot.cursorKey()
        require(cursor < old.cursor || (key != null && old.cursorKey != null && key != old.cursorKey))
        val records = snapshot.getJSONArray("records")
        val server = List(records.length()) { records.getJSONObject(it).record() }.associateBy { it.id }.toMutableMap()
        val ops = frozen().associateBy { it.id }
        allRows().forEach { local ->
            val remote = server.remove(local.id)
            if (remote == null && local.version == 0L) return@forEach
            ops[local.id]?.let { ack(it.opId) }
            val restored = remote ?: StoredRecord(local.id, local.kind, "{}", 0, true, false)
            if (local.deleted == restored.deleted && local.data == restored.data) {
                put(restored)
            } else {
                put(local.copy(version = restored.version, dirty = true, remoteData = restored.data,
                    remoteDeleted = restored.deleted, rejected = false))
            }
        }
        server.values.forEach { put(it) }
        put(Checkpoint(cursor = cursor, syncedAt = 0, cursorKey = key))
    }

    @Transaction
    open suspend fun previewDeviceEntries(entries: List<Entry>): List<DeviceCandidate> {
        if (entries.isEmpty()) return emptyList()
        val first = entries.minOf { it.date }.toString().take(7)
        val last = entries.maxOf { it.date }.toString().take(7)
        val peers = devicePeers("%$first%", "%$last%")
            .map { readEntry(it.id, it.kind, JSONObject(it.data)) }.toMutableList()
        return entries.distinctBy { it.id }.mapNotNull { entry ->
            val old = read(entry.id)
            val stamp = if (old != null) deviceSnapshot(entry.id) else null
            deviceCandidate(entry, old, stamp, peers)?.also { if (old == null) peers.add(entry) }
        }
    }

    // Recheck inside the write transaction. A manual preview can remain open while a
    // worker imports or a sync pulls a correction/deletion from a different device.
    @Transaction
    open suspend fun importDeviceEntries(entries: List<Entry>, approved: List<DeviceCandidate>? = null): Int {
        val selection = approved?.associateBy { it.entry.id }
        val candidates = previewDeviceEntries(entries)
        var saved = 0
        for (item in candidates) {
            val row = item.entry
            if (selection == null) {
                if (!item.automatic) continue
            } else {
                val review = selection[row.id] ?: continue
                if (review.entry != row || review.previous != item.previous ||
                    item.possibleDuplicate && !review.possibleDuplicate) continue
            }
            edit(row.id, row.kind.wireName, row.toData().toString(), false)
            rememberDevice(row.deviceSnapshot())
            saved++
        }
        return saved
    }

    // A 422 means validation rejected the entire transaction before any writes.
    // Keep the first frozen operation for an isolated retry; regroup the others later.
    @Transaction
    open suspend fun reject(batch: Batch) {
        if (batch.operations.size > 1) {
            batch.operations.drop(1).forEach { ack(it.opId) }
        } else {
            val op = batch.operations.single()
            val row = requireNotNull(read(op.id))
            if (row.data == op.data && row.deleted == op.deleted) put(row.copy(rejected = true))
            ack(op.opId)
        }
    }

    @Transaction
    open suspend fun resolve(expected: StoredRecord, keepLocal: Boolean) {
        check(read(expected.id) == expected)
        forgetDevice(expected.id)
        put(expected.resolve(keepLocal))
    }

    @Transaction
    open suspend fun prepare(): Batch {
        val frozen = frozen().ifEmpty {
            pending().map { it.freeze().also { op -> enqueue(op) } }
        }
        val checkpoint = checkpoint()
        return Batch(checkpoint?.cursor ?: 0, frozen, checkpoint?.cursorKey)
    }

    @Transaction
    open suspend fun applyPage(batch: Batch, page: JSONObject): Boolean {
        val cursor = page.getLong("cursor")
        val more = page.getBoolean("has_more")
        require(cursor >= batch.cursor && (!more || cursor > batch.cursor))
        val results = page.getJSONArray("results")
        val remaining = batch.operations.associateBy { it.opId }.toMutableMap()
        for (i in 0 until results.length()) {
            val result = results.getJSONObject(i)
            val sent = requireNotNull(remaining.remove(result.getString("op_id")))
            val status = result.getString("status")
            require(status == "applied" || status == "conflict")
            val current = requireNotNull(read(sent.id))
            put(current.acknowledge(sent, result.getJSONObject("record").record(), status == "conflict"))
            ack(sent.opId)
        }
        require(remaining.isEmpty())
        val changes = page.getJSONArray("changes")
        for (i in 0 until changes.length()) {
            val record = changes.getJSONObject(i).record()
            val local = read(record.id)
            if (local == null || local.version < record.version) put(local?.merge(record) ?: record)
        }
        val again = more || pending().isNotEmpty()
        put(Checkpoint(cursor = cursor, cursorKey = page.cursorKey(), syncedAt = if (again) checkpoint()?.syncedAt ?: 0 else System.currentTimeMillis()))
        return again
    }
}

@Database(entities = [StoredRecord::class, Outbox::class, Checkpoint::class, DeviceSnapshot::class], version = 3, exportSchema = false)
abstract class HealthDatabase : RoomDatabase() {
    abstract fun dao(): HealthDao

    companion object {
        val migration1To2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE Checkpoint ADD COLUMN cursorKey TEXT")
            }
        }
        val migration2To3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE DeviceSnapshot (id TEXT NOT NULL PRIMARY KEY, stamp TEXT NOT NULL)")
            }
        }
    }
}
