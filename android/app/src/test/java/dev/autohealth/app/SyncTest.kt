package dev.autohealth.app

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class SyncTest {
    private val local = StoredRecord("a", "health", """{"amount":72}""", 3, false, true)

    @Test fun retryDoesNotRewriteAnOutstandingMutation() {
        val pending = local.freeze()
        val edit = local.copy(data = """{"amount":74}""")
        assertEquals(72, pending.json().getJSONObject("data").getInt("amount"))
        val next = edit.acknowledge(pending, local.copy(version = 4, dirty = false), false)
        assertTrue(next.dirty)
        assertEquals(4L, next.version)
        assertEquals(edit.data, next.data)
        assertNotEquals(pending.opId, next.freeze().opId)
    }

    @Test fun conflictWithDeletionNeedsExplicitResolution() {
        val remote = local.copy(version = 4, deleted = true, dirty = false, data = "{}")
        val conflict = local.acknowledge(local.freeze(), remote, true)
        assertEquals(local.data, conflict.data)
        assertTrue(conflict.resolve(false).deleted)
        val chosen = conflict.resolve(true)
        assertFalse(chosen.deleted)
        assertTrue(chosen.dirty)
        assertEquals(4L, chosen.freeze().json().getLong("base_version"))
        assertEquals(chosen, chosen.merge(remote))
    }

    @Test fun stalePullCannotUndoDelete() {
        val tombstone = local.copy(version = 5, dirty = false, deleted = true)
        assertEquals(tombstone, tombstone.merge(local.copy(dirty = false)))
    }

    @Test fun codecKeepsSetsTimezoneAndUnknowns() {
        val e = Entry(kind = Kind.Training, name = "划船", date = LocalDate.of(2026, 1, 1),
            timezone = "Asia/Shanghai", setDetails = listOf(SetDetail(3.5, 4), SetDetail(4.0, 3, 7.5)),
            sessionId = "20000000-0000-4000-8000-000000000000")
        val json = e.toData()
        assertFalse(json.has("amount"))
        assertEquals(e, readEntry(e.id, "workout", JSONObject(json.toString())))
    }

    @Test fun rejectInsecureOrAmbiguousOrigins() {
        assertEquals("https://example.test:8443", normalizeOrigin("https://example.test:8443/"))
        listOf("http://localhost", "https://x@y", "https://x/path", "https://x?user=1").forEach {
            assertThrows(IllegalArgumentException::class.java) { normalizeOrigin(it) }
        }
    }
}
