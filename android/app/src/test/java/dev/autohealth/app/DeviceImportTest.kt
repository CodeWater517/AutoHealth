package dev.autohealth.app

import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.*
import androidx.health.connect.client.records.metadata.DataOrigin
import androidx.health.connect.client.records.metadata.Metadata
import org.junit.Assert.*
import org.junit.Test
import java.time.*
import java.util.UUID

class DeviceImportTest {
    private val date = LocalDate.of(2026, 12, 25)
    private val zone = ZoneId.of("Asia/Shanghai")
    private val start = Instant.parse("2026-12-24T23:30:00Z")
    private val finish = start.plusSeconds(1800)
    private val first = deviceMeasurement("步数", 120.0, date, zone.id)!!
    private val updated = first.copy(amount = 4700.0)
    private fun Entry.stored() = StoredRecord(id, kind.wireName, toData().toString(), 1, false, false)
    private fun session(type: Int, segments: List<ExerciseSegment> = emptyList()) =
        ExerciseSessionRecord(start, null, finish, null, type, segments = segments,
            metadata = Metadata(id = "sample", dataOrigin = DataOrigin("sample.device")))

    @Test fun compatibilityAndBackendLimits() {
        assertEquals(UUID.nameUUIDFromBytes("HealthConnect|步数|2026-12-25".toByteArray()).toString(), first.id)
        assertEquals("日均心率", deviceMeasurement("心率", 69.0, date, zone.id)!!.name)
        assertEquals(LocalTime.of(1, 3), deviceMeasurement("体重", 81.1, date, zone.id, "scale",
            LocalTime.of(1, 3, 45, 1))!!.measuredTime)
        assertEquals(0.0, deviceMeasurement("步数", 0.0, date, zone.id)!!.amount!!, 0.0)
        for ((name, amount) in listOf("步数" to -1.0, "步数" to 2.5, "睡眠时长" to 24.1, "体脂率" to 101.0,
            "血氧饱和度" to 102.0, "瘦体重" to 0.0, "体重" to Double.NaN, "心率变异性" to Double.POSITIVE_INFINITY,
            "静息心率" to 0.0, "未知" to 1.0)) {
            assertNull(deviceMeasurement(name, amount, date, zone.id))
        }
    }

    @Test fun dailyWindowsStopAtNowAndFollowDaylightSavings() {
        val ny = ZoneId.of("America/New_York")
        val now = Instant.parse("2026-03-10T11:30:00Z")
        val days = deviceDays(now, ny)
        assertEquals(8, days.size)
        assertEquals(now, days.first().end)
        assertEquals(23L, Duration.between(days[2].start, days[2].end).toHours())
        days.zipWithNext().forEach { (later, earlier) -> assertEquals(earlier.end, later.start) }
        val midnight = deviceDays(LocalDate.of(2026, 11, 2).atStartOfDay(ny).toInstant(), ny)
        assertEquals(7, midnight.size)
        assertEquals(25L, Duration.between(midnight.first().start, midnight.first().end).toHours())
    }

    @Test fun permissionsAreSeparateAndDoNotSilentlyExpand() {
        val exercise = HealthPermission.getReadPermission(ExerciseSessionRecord::class)
        val distance = HealthPermission.getReadPermission(DistanceRecord::class)
        val weight = HealthPermission.getReadPermission(WeightRecord::class)
        val read = DeviceAccess(true, setOf(weight, distance), true, false)
        assertEquals(setOf(weight), read.readable)
        assertTrue(read.permits(setOf(weight), false))
        assertFalse(read.permits(setOf(weight), true))
        assertFalse(read.permits(emptySet(), false))
        val all = read.copy(granted = read.granted + exercise, backgroundGranted = true)
        assertTrue(all.permits(setOf(weight), true))
        assertFalse(all.copy(backgroundSupported = false).permits(setOf(weight), true))
        assertTrue(all.permits(setOf(exercise, distance), true))
        assertFalse(all.copy(granted = setOf(exercise)).permits(setOf(exercise, distance), true))
        assertEquals(12, devicePermissions.size)
    }

    @Test fun refreshOnlyPristineRowsOfTheSameLocalDay() {
        val stamp = first.deviceSnapshot()
        val stored = first.stored()
        val candidate = requireNotNull(deviceCandidate(updated, stored, stamp, emptyList()))
        assertEquals(first, candidate.previous)
        assertTrue(candidate.automatic)
        assertEquals(updated, candidate.entry)
        assertNull(deviceCandidate(first, stored, stamp, emptyList()))
        assertNull(deviceCandidate(updated, stored, null, emptyList()))
        assertNull(deviceCandidate(updated, stored.copy(deleted = true, data = "{}"), stamp, emptyList()))
        assertNull(deviceCandidate(updated, stored.copy(remoteData = "{}"), stamp, emptyList()))
        assertNull(deviceCandidate(updated, stored.copy(rejected = true), stamp, emptyList()))
        assertNull(deviceCandidate(updated.copy(timezone = "UTC"), stored, stamp, emptyList()))
        assertNull(deviceCandidate(updated, first.copy(notes = "手动修正").stored(), stamp, emptyList()))
        assertNull(deviceCandidate(updated, first.copy(amount = 9.0).stored(), stamp, emptyList()))
        assertNull(deviceCandidate(updated.copy(source = "手动记录"), null, null, emptyList()))
    }

    @Test fun overlappingDataRequiresExplicitChoiceButSeparateRunsDoNot() {
        val manual = first.copy(id = "other", source = "手动记录")
        assertFalse(deviceCandidate(first, null, null, listOf(manual))!!.automatic)
        val run = session(ExerciseSessionRecord.EXERCISE_TYPE_RUNNING).asCardio(zone, null, null, null)!!
        val other = run.copy(id = "other", measuredTime = run.measuredTime!!.plusMinutes(1))
        assertFalse(deviceCandidate(run, null, null, listOf(other))!!.automatic)
        assertTrue(deviceCandidate(run, null, null, listOf(other.copy(measuredTime = LocalTime.NOON)))!!.automatic)
        assertFalse(deviceCandidate(run, null, null, listOf(other.copy(measuredTime = null)))!!.automatic)
    }

    @Test fun exerciseUsesActualActivityAndNeverDeletesMissingDistanceOrBurn() {
        val run = session(ExerciseSessionRecord.EXERCISE_TYPE_RUNNING,
            listOf(ExerciseSegment(start, start.plusSeconds(60), ExerciseSegment.EXERCISE_SEGMENT_TYPE_PAUSE)))
        val row = run.asCardio(zone, null, 5.02098, 210.484)!!
        assertEquals(date, row.date)
        assertEquals(LocalTime.of(7, 30), row.measuredTime)
        assertEquals("跑步", row.name)
        assertEquals(29.0, row.duration!!, 0.0)
        assertEquals(5.021, row.distance!!, 0.0)
        assertEquals(210.5, row.burn!!, 0.0)
        assertEquals(row.id, row.sessionId)
        assertEquals(row.id, UUID.fromString(row.id).toString())
        val later = run.asCardio(zone, Duration.ofMinutes(28), null, null)!!
        val retained = deviceCandidate(later, row.stored(), row.deviceSnapshot(), emptyList())!!.entry
        assertEquals(row.copy(duration = 28.0), retained)
        assertNull(run.asCardio(zone, Duration.ZERO, 0.0, 0.0))
        assertNull(run.asCardio(zone, Duration.ofHours(3), 0.0, 0.0))
        assertNull(session(ExerciseSessionRecord.EXERCISE_TYPE_YOGA).asCardio(zone, null, null, null))
    }

    @Test fun strengthRequiresExplicitSegmentsAndStaysOutOfAutomaticImport() {
        val type = ExerciseSessionRecord.EXERCISE_TYPE_STRENGTH_TRAINING
        assertNull(session(type).asCardio(zone, Duration.ofMinutes(30), null, null))
        assertTrue(session(type).strengthSegments(zone).isEmpty())
        val strength = session(type, listOf(
            ExerciseSegment(start, start.plusSeconds(20), ExerciseSegment.EXERCISE_SEGMENT_TYPE_BENCH_PRESS, 10),
            ExerciseSegment(start.plusSeconds(20), start.plusSeconds(50), ExerciseSegment.EXERCISE_SEGMENT_TYPE_REST),
            ExerciseSegment(start.plusSeconds(60), start.plusSeconds(80), ExerciseSegment.EXERCISE_SEGMENT_TYPE_SQUAT, 0),
            ExerciseSegment(start.plusSeconds(90), start.plusSeconds(110), ExerciseSegment.EXERCISE_SEGMENT_TYPE_SQUAT, 8)))
        val rows = strength.strengthSegments(zone)
        assertEquals(listOf("卧推", "深蹲"), rows.map { it.name })
        assertEquals(listOf(10, 8), rows.map { it.reps })
        assertEquals(1, rows.map { it.sessionId }.distinct().size)
        assertEquals(2, rows.map { it.id }.distinct().size)
        assertEquals(rows, strength.strengthSegments(zone))
        for (row in rows) {
            assertEquals(1, row.sets)
            assertNull(row.amount)
            assertFalse(row.isCardio)
            assertFalse(deviceCandidate(row, null, null, emptyList())!!.automatic)
            assertEquals(row, readEntry(row.id, "workout", row.toData()))
        }
    }
}
