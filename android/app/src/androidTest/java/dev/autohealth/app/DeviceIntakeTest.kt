package dev.autohealth.app

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.WeightRecord
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

// No real account, platform permissions, WorkManager jobs or persistent user records.
class DeviceIntakeTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    private val first = deviceMeasurement("步数", 150.0, LocalDate.of(2026, 12, 26), "Asia/Shanghai")!!
    private val updated = first.copy(amount = 2300.0)
    private val steps = HealthPermission.getReadPermission(StepsRecord::class)
    private val weight = HealthPermission.getReadPermission(WeightRecord::class)
    private val permissions = setOf(steps)

    private class Store : DataStore<Preferences> {
        override val data = MutableStateFlow(emptyPreferences())
        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
            transform(data.value).also { data.value = it }
    }

    private inner class Fixture : DeviceReader {
        val db = Room.inMemoryDatabaseBuilder(app, HealthDatabase::class.java).build()
        val dao = db.dao()
        val account = MutableStateFlow(Account("https://device.test", "mock", true))
        var access = DeviceAccess(true, permissions, true, true)
        var scopeUsed = emptySet<String>()
        var calls = 0
        var syncs = 0
        var scheduled: String? = null
        var result: suspend () -> DeviceBatch = { DeviceBatch(listOf(first)) }
        val intake = DeviceIntake(Store(), account, dao, this, { scheduled = it }, { syncs++ })

        override suspend fun access() = access
        override suspend fun read(scope: Set<String>, manual: Boolean): DeviceBatch {
            calls++
            scopeUsed = scope
            return result()
        }
    }

    private fun checkIntake(test: suspend Fixture.() -> Unit) = runBlocking {
        val fixture = Fixture()
        try {
            withTimeout(15_000) { fixture.test() }
        } finally {
            fixture.db.close()
        }
    }

    @Test fun repeatedImportUpdatesOneRowAndPreservesFrozenSyncAndManualEdits() = checkIntake {
        assertEquals(1, dao.importDeviceEntries(listOf(first, first)))
        assertEquals(0, dao.importDeviceEntries(listOf(first)))
        val sent = dao.prepare()
        assertEquals(1, dao.importDeviceEntries(listOf(updated)))
        assertEquals(1, dao.allRows().size)
        assertEquals(sent, dao.prepare())
        assertEquals(2300, JSONObject(dao.read(first.id)!!.data).getInt("amount"))
        val human = updated.copy(amount = 4700.0)
        dao.editDraft(human.id, "health", human.toData().toString(), false, 0)
        assertNull(dao.deviceSnapshot(first.id))
        assertEquals(0, dao.importDeviceEntries(listOf(first)))
        assertEquals(4700, JSONObject(dao.read(first.id)!!.data).getInt("amount"))
        dao.edit(first.id, null, "{}", true)
        assertEquals(0, dao.importDeviceEntries(listOf(updated)))
        assertTrue(dao.read(first.id)!!.deleted)
    }

    @Test fun editingCannotUndoAnUnsyncedDeviceRefreshWithTheSameVersion() = checkIntake {
        dao.importDeviceEntries(listOf(first))
        val version = requireNotNull(dao.read(first.id)).version
        dao.importDeviceEntries(listOf(updated))
        val latest = requireNotNull(dao.read(first.id))
        assertTrue(latest.dirty)
        assertEquals(version, latest.version)
        try {
            dao.editDraft(first.id, "health", first.copy(notes = "补充").toData().toString(), false, version, first)
            fail("editing a stale device reading must require a new review")
        } catch (_: RecordChangedException) {
            assertEquals(latest, dao.read(first.id))
            assertNotNull(dao.deviceSnapshot(first.id))
        }
        val reviewed = updated.copy(notes = "已核对新数值")
        dao.editDraft(first.id, "health", reviewed.toData().toString(), false, version, updated)
        assertEquals(reviewed, readEntry(first.id, "health", JSONObject(dao.read(first.id)!!.data)))
        assertNull(dao.deviceSnapshot(first.id))
    }

    @Test fun stalePreviewCannotRollBackNewerBackgroundData() = checkIntake {
        val preview = intake.preview()
        assertTrue(preview.choices.single().automatic)
        assertTrue(dao.allRows().isEmpty())
        dao.importDeviceEntries(listOf(updated))
        assertEquals(0, intake.save(preview, setOf(first.id)))
        assertEquals(0, syncs)
        assertEquals(2300, JSONObject(dao.read(first.id)!!.data).getInt("amount"))
    }

    @Test fun manualReviewHonorsSelectionAndChecksPermissionsAgain() = checkIntake {
        val local = first.copy(id = "manual", source = "手动记录")
        dao.edit(local.id, "health", local.toData().toString(), false)
        assertEquals(0, dao.importDeviceEntries(listOf(first)))
        val preview = intake.preview()
        assertTrue(preview.choices.single().possibleDuplicate)
        assertEquals(0, intake.save(preview, emptySet()))
        access = access.copy(granted = emptySet())
        try {
            intake.save(preview, setOf(first.id))
            fail("saving after revocation")
        } catch (_: SecurityException) {
            assertNull(dao.read(first.id))
        }
        access = access.copy(granted = permissions)
        assertEquals(1, intake.save(preview, setOf(first.id)))
        assertEquals(1, syncs)
        assertEquals(2, dao.allRows().size)
    }

    @Test fun scopeStaysFixedAndRevocationStopsThePeriodicJob() = checkIntake {
        assertFalse(intake.status.first().enabled)
        assertNull(scheduled)
        intake.enable(permissions)
        val token = requireNotNull(scheduled)
        access = access.copy(granted = permissions + weight)
        assertTrue(intake.collect(token))
        assertEquals(permissions, scopeUsed)
        assertEquals(1, syncs)
        assertEquals(1, intake.status.first().saved)
        access = access.copy(backgroundGranted = false)
        assertTrue(intake.collect(token))
        assertEquals(1, calls)
        assertFalse(intake.status.first().enabled)
        assertTrue(intake.status.first().notice.isNotEmpty())
        assertNull(scheduled)
        assertTrue(intake.preview().choices.isEmpty())
    }

    @Test fun logoutOrDifferentAccountPreventsImport() = checkIntake {
        intake.enable(permissions)
        val oldToken = requireNotNull(scheduled)
        account.value = account.value.copy(loggedIn = false)
        assertTrue(intake.collect(oldToken))
        assertEquals(0, calls)
        assertNull(scheduled)
        account.value = account.value.copy(loggedIn = true)
        intake.enable(permissions)
        account.value = account.value.copy(user = "other")
        intake.restore()
        assertNull(scheduled)
        assertTrue(dao.allRows().isEmpty())
    }

    @Test fun switchingOffDuringReadPreventsLateWritesEvenAfterReenable() = checkIntake {
        val started = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        result = {
            started.complete(Unit)
            resume.await()
            DeviceBatch(listOf(first))
        }
        intake.enable(permissions)
        val stale = requireNotNull(scheduled)
        kotlinx.coroutines.coroutineScope {
            val scan = async { intake.collect(stale) }
            started.await()
            intake.disable()
            intake.enable(permissions)
            resume.complete(Unit)
            assertTrue(scan.await())
        }
        assertNotEquals(stale, scheduled)
        assertEquals(0, syncs)
        assertTrue(dao.allRows().isEmpty())
    }

    @Test fun temporaryFailureRetriesAndPartialResultsNeverClearRows() = checkIntake {
        intake.enable(permissions)
        val token = requireNotNull(scheduled)
        result = { throw java.io.IOException() }
        assertFalse(intake.collect(token))
        assertTrue(intake.status.first().enabled)
        assertTrue(intake.status.first().notice.isNotEmpty())
        result = { DeviceBatch(listOf(first), partial = true) }
        assertFalse(intake.collect(token))
        assertEquals(1, syncs)
        result = { DeviceBatch(emptyList()) }
        assertTrue(intake.collect(token))
        assertEquals(1, dao.allRows().size)
        assertTrue(intake.status.first().notice.isEmpty())
    }
}
