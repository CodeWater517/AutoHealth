package dev.autohealth.app

import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class OfflineTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun migrationPreservesExistingCheckpointAndFrozenOperation() = runBlocking {
        val name = UUID.randomUUID().toString() + ".db"
        context.getDatabasePath(name).parentFile?.mkdirs()
        try {
            context.openOrCreateDatabase(name, 0, null).use { old ->
                old.execSQL("CREATE TABLE StoredRecord (id TEXT NOT NULL PRIMARY KEY, kind TEXT NOT NULL, data TEXT NOT NULL, version INTEGER NOT NULL, deleted INTEGER NOT NULL, dirty INTEGER NOT NULL, remoteData TEXT, remoteDeleted INTEGER NOT NULL, rejected INTEGER NOT NULL)")
                old.execSQL("CREATE TABLE Outbox (id TEXT NOT NULL PRIMARY KEY, opId TEXT NOT NULL, kind TEXT NOT NULL, base INTEGER NOT NULL, deleted INTEGER NOT NULL, data TEXT NOT NULL)")
                old.execSQL("CREATE TABLE Checkpoint (singleton INTEGER NOT NULL PRIMARY KEY, cursor INTEGER NOT NULL, syncedAt INTEGER NOT NULL)")
                old.execSQL("INSERT INTO Checkpoint VALUES(1, 8, 12345)")
                old.execSQL("INSERT INTO StoredRecord VALUES('id', 'health', '{}', 3, 1, 1, NULL, 0, 0)")
                old.execSQL("INSERT INTO Outbox VALUES('id', 'immutable', 'health', 3, 1, '{}')")
                old.version = 1
            }
            val db = Room.databaseBuilder(context, HealthDatabase::class.java, name)
                .addMigrations(HealthDatabase.migration1To2, HealthDatabase.migration2To3).build()
            try {
                val batch = db.dao().prepare()
                assertEquals(8L, batch.cursor)
                assertFalse(batch.json().has("cursor_key"))
                assertEquals("immutable", batch.operations.single().opId)
                assertTrue(requireNotNull(db.dao().read("id")).deleted)
            } finally {
                db.close()
            }
        } finally {
            context.deleteDatabase(name)
        }
        Unit
    }

    @Test fun restoredHistoryWithSameVersionNeedsExplicitChoice() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, HealthDatabase::class.java).build()
        try {
            val dao = db.dao()
            val initial = JSONObject("""{"cursor":7,"changes":[],"results":[],"has_more":false}""")
                .put("cursor_key", "a".repeat(64))
            val empty = dao.prepare()
            assertFalse(empty.json().has("cursor_key"))
            dao.applyPage(empty, initial)
            dao.put(StoredRecord("a", "health", """{"amount":75}""", 2, false, true))
            dao.put(StoredRecord("b", "health", """{"amount":78}""", 2, false, false))
            val frozen = dao.prepare()
            assertEquals("a".repeat(64), frozen.json().optString("cursor_key"))
            val snapshot = JSONObject().put("cursor", 8).put("cursor_key", "b".repeat(64))
                .put("records", JSONArray().apply {
                    for (id in listOf("a", "b")) put(JSONObject().put("id", id).put("kind", "health")
                        .put("version", 2).put("deleted", false).put("data", JSONObject().put("amount", 71)))
                })
            dao.recover(snapshot)
            val next = dao.prepare()
            assertEquals("b".repeat(64), next.json().getString("cursor_key"))
            assertTrue(next.operations.isEmpty())
            assertEquals("""{"amount":75}""", requireNotNull(dao.read("a")).data)
            assertEquals("""{"amount":71}""", requireNotNull(dao.read("a")).remoteData)
            assertEquals("""{"amount":71}""", requireNotNull(dao.read("b")).remoteData)
        } finally {
            db.close()
        }
        Unit
    }

    @Test fun staleEditorCannotOverwritePulledData() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, HealthDatabase::class.java).build()
        try {
            val dao = db.dao()
            dao.put(StoredRecord("a", "health", """{"amount":72}""", 2, false, false))
            dao.editDraft("a", "health", """{"amount":75}""", false, 1)
            val conflict = requireNotNull(dao.read("a"))
            assertEquals("""{"amount":72}""", conflict.remoteData)
            assertEquals("""{"amount":75}""", conflict.data)
            assertTrue(dao.prepare().operations.isEmpty())
        } finally {
            db.close()
        }
        Unit
    }

    @Test fun rejectedBatchDoesNotBlockOtherRecords() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, HealthDatabase::class.java).build()
        try {
            val dao = db.dao()
            dao.edit("invalid", "health", "{}", false)
            dao.edit("valid", "health", """{"amount":70}""", false)
            val original = dao.prepare()
            dao.reject(original)
            val isolated = dao.prepare()
            assertEquals(1, isolated.operations.size)
            assertEquals(original.operations.first(), isolated.operations.single())
            dao.reject(isolated)
            assertTrue(requireNotNull(dao.read("invalid")).rejected)
            assertEquals("valid", dao.prepare().operations.single().id)
            dao.edit("invalid", "health", """{"amount":68}""", false)
            assertFalse(requireNotNull(dao.read("invalid")).rejected)
        } finally {
            db.close()
        }
        Unit
    }

    @Test fun restartRetryDeleteConflictAndPagination() = runBlocking {
        val name = UUID.randomUUID().toString() + ".db"
        context.getDatabasePath(name).parentFile?.mkdirs()
        fun open() = Room.databaseBuilder(context, HealthDatabase::class.java, name).build()
        var db = open()
        try {
            val id = UUID.randomUUID().toString()
            db.dao().edit(id, "health", """{"amount":70}""", false)
            val batch = db.dao().prepare()
            db.close()
            db = open()
            val dao = db.dao()
            assertEquals(batch.json().toString(), dao.prepare().json().toString())
            dao.edit(id, null, "{}", true)
            assertEquals(batch, dao.prepare())
            fun result(sent: Batch, version: Int, status: String): JSONObject {
                val record = JSONObject().put("id", id).put("kind", "health")
                    .put("version", version).put("data", JSONObject().put("amount", 70 + version)).put("deleted", false)
                val ack = JSONObject().put("op_id", sent.operations.single().opId).put("status", status).put("record", record)
                return JSONObject().put("cursor", version).put("has_more", false)
                    .put("results", JSONArray().put(ack)).put("changes", JSONArray().put(record))
            }
            assertTrue(dao.applyPage(batch, result(batch, 1, "applied")))
            val deletion = dao.prepare()
            assertTrue(deletion.operations.single().deleted)
            assertEquals(1L, deletion.operations.single().base)
            assertFalse(dao.applyPage(deletion, result(deletion, 2, "conflict")))
            val conflict = requireNotNull(dao.read(id))
            assertTrue(conflict.deleted)
            assertNotNull(conflict.remoteData)
            assertTrue(dao.prepare().operations.isEmpty())
            dao.resolve(conflict, true)
            val retry = dao.prepare()
            assertEquals(2L, retry.cursor)
            assertEquals(2L, retry.operations.single().base)
            assertNotEquals(deletion.operations.single().opId, retry.operations.single().opId)
            val page = result(retry, 3, "applied")
            page.getJSONArray("changes").getJSONObject(0).put("deleted", true).put("data", JSONObject())
            page.put("has_more", true)
            assertTrue(dao.applyPage(retry, page))
            db.close()
            db = open()
            assertTrue(requireNotNull(db.dao().read(id)).deleted)
            assertTrue(db.dao().prepare().operations.isEmpty())
            assertEquals(3L, db.dao().prepare().cursor)
        } finally {
            db.close()
            context.deleteDatabase(name)
        }
        Unit
    }
}
