package dev.autohealth.app

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.time.LocalDate
import java.util.UUID

/** Opt-in only: disposable emulator, loopback test server and local debug trust root. */
class LocalHttpsTest {
    @Test fun authenticateSyncRetryConflictDeleteAndLogout() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val credentials = context.filesDir.resolve("loopback-qa.json")
        assumeTrue(credentials.isFile)
        val auth = JSONObject(credentials.readText())
        val repo = HealthRepository.get(context)
        val api = repo.api
        api.login("https://127.0.0.1:18443", auth.getString("username"), auth.getString("password"))
        assertTrue(api.account.first().loggedIn)
        val e = Entry(kind = Kind.Training, name = "划船", date = LocalDate.now(),
            timezone = "Asia/Shanghai", sessionId = UUID.randomUUID().toString(),
            setDetails = listOf(SetDetail(5.0, 3, 8.0)))
        val dao = repo.dao
        dao.edit(e.id, "workout", e.toData().toString(), false)
        val batch = dao.prepare()
        api.request("sync", batch.json()) // Simulate losing the response after commit.
        repo.exchange()
        val row = requireNotNull(dao.read(e.id))
        assertFalse(row.dirty)
        assertEquals(1L, row.version)
        assertEquals(e, readEntry(e.id, row.kind, JSONObject(row.data)))
        // Simulate a restored server whose history was rewritten to the same cursor.
        val original = requireNotNull(dao.checkpoint())
        assertNotNull(original.cursorKey)
        dao.put(original.copy(cursorKey = "0".repeat(64)))
        dao.edit(e.id, row.kind, e.copy(notes = "本机草稿").toData().toString(), false)
        repo.exchange()
        val divergent = requireNotNull(dao.read(e.id))
        assertTrue(divergent.data.contains("本机草稿"))
        assertEquals(row.data, divergent.remoteData)
        assertEquals(original.cursorKey, dao.prepare().cursorKey)
        dao.resolve(divergent, false)
        val other = row.copy(data = e.copy(notes = "第二台设备").toData().toString()).freeze()
        api.request("sync", Batch(0, listOf(other)).json())
        dao.edit(e.id, null, "{}", true)
        repo.exchange()
        val conflict = requireNotNull(dao.read(e.id))
        assertTrue(conflict.deleted)
        assertTrue(requireNotNull(conflict.remoteData).contains("第二台设备"))
        dao.resolve(conflict, true)
        repo.exchange()
        val records = api.request("export", null).getJSONArray("records")
        assertTrue((0 until records.length()).map { records.getJSONObject(it) }
            .single { it.getString("id") == e.id }.getBoolean("deleted"))
        // Simulate an older restored server and a client with an unuploaded edit.
        dao.put(Checkpoint(cursor = 900000L, syncedAt = 0))
        dao.put(StoredRecord("lost", "health", """{"amount":77}""", 3, false, false))
        repo.exchange()
        assertTrue(dao.prepare().cursor < 900000L)
        assertTrue(requireNotNull(dao.read("lost")).remoteDeleted)
        assertTrue(api.logout())
        assertFalse(api.account.first().loggedIn)
        Unit
    }
}
