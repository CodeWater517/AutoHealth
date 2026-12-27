package dev.autohealth.app

import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.aggregate.AggregationResult
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.*
import androidx.health.connect.client.records.metadata.DataOrigin
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.request.AggregateRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.response.ReadRecordsResponse
import androidx.health.connect.client.time.TimeRangeFilter
import androidx.health.connect.client.units.Mass
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.lang.reflect.Proxy
import java.time.Instant
import java.time.ZoneId

class HealthConnectSourceTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private val now = Instant.parse("2026-12-26T07:00:00Z")
    private val start = now.minusSeconds(3600)
    private val end = start.plusSeconds(1800)
    private val origin = DataOrigin("example.fit")
    private val scale = HealthPermission.getReadPermission(WeightRecord::class)
    private val exercise = HealthPermission.getReadPermission(ExerciseSessionRecord::class)

    // Use only public SDK request/result types. No system service or real device data is needed.
    private fun client(action: (Any) -> Any): HealthConnectClient =
        Proxy.newProxyInstance(HealthConnectClient::class.java.classLoader,
            arrayOf(HealthConnectClient::class.java)) { _, method, args ->
            check(method.name == "readRecords" || method.name == "aggregate")
            action(requireNotNull(args.first()))
        } as HealthConnectClient

    @Test fun stepsUseLocalDailyAggregatesIncludingTodayAndDoNotInventMissingDays() = runBlocking {
        val metric = StepsRecord.COUNT_TOTAL
        val expected = deviceDays(now, zone).map {
            AggregateRequest(setOf(metric), TimeRangeFilter.between(it.start, it.end))
        }
        var requests = 0
        val service = client { request ->
            assertEquals(expected[requests++], request)
            val values = when (requests) {
                1 -> mapOf(metric.metricKey to 2424L)
                3 -> mapOf(metric.metricKey to 0L)
                else -> emptyMap()
            }
            AggregationResult(values, emptyMap(), setOf(origin))
        }
        val result = readHealthConnect(service, setOf(HealthPermission.getReadPermission(StepsRecord::class)),
            false, now, zone)
        assertFalse(result.partial)
        assertEquals(8, requests)
        assertEquals(listOf(2424.0, 0.0), result.entries.map { it.amount })
        assertEquals("2026-12-26", result.entries.first().date.toString())
    }

    @Test fun aDenseSeriesFetchesOnlyMissingDaysAndIgnoresUnlicensedTypes() = runBlocking {
        fun weighing(id: String, time: Instant, value: Double) =
            WeightRecord(time, null, Mass.kilograms(value), Metadata(id = id, dataOrigin = origin))
        var reads = 0
        val service = client { request ->
            val params = request as ReadRecordsRequest<*>
            assertEquals(WeightRecord::class, params.recordType)
            assertFalse(params.ascendingOrder)
            reads++
            when (reads) {
                1 -> ReadRecordsResponse(listOf(weighing("latest", end, 70.0), weighing("prior", start, 69.0)), "more")
                2 -> ReadRecordsResponse(listOf(weighing("yesterday", start.minusSeconds(86400), 71.0)), null)
                else -> ReadRecordsResponse(emptyList<WeightRecord>(), null)
            }
        }
        val result = readHealthConnect(service, setOf(scale), true, now, zone)
        assertEquals(8, reads)
        assertEquals(listOf(70.0, 71.0), result.entries.map { it.amount })
        assertEquals(deviceId("体重", "latest"), result.entries.first().id)
    }

    @Test fun leanMassAndDayAggregatesUseTheWireMeasuresAndCorrectUnits() = runBlocking {
        val lean = HealthPermission.getReadPermission(LeanBodyMassRecord::class)
        val heart = HealthPermission.getReadPermission(HeartRateRecord::class)
        val sleep = HealthPermission.getReadPermission(SleepSessionRecord::class)
        var day = 0
        val service = client { request ->
            if (request is ReadRecordsRequest<*>) {
                assertEquals(LeanBodyMassRecord::class, request.recordType)
                ReadRecordsResponse(listOf(LeanBodyMassRecord(end, null, Mass.kilograms(52.3),
                    Metadata(id = "scale-lean", dataOrigin = origin))), null)
            } else {
                val values = if (day++ == 0) mapOf(HeartRateRecord.BPM_AVG.metricKey to 69L,
                    SleepSessionRecord.SLEEP_DURATION_TOTAL.metricKey to 26_100_000L) else emptyMap()
                AggregationResult(values, emptyMap(), setOf(origin))
            }
        }
        val measurements = readHealthConnect(service, setOf(lean, heart, sleep), false, now, zone)
            .entries.associateBy { it.measure }
        assertEquals(3, measurements.size)
        assertEquals(52.3, measurements.getValue("瘦体重").amount!!, 0.001)
        assertEquals("日均心率", measurements.getValue("心率").name)
        assertEquals(69.0, measurements.getValue("心率").amount!!, 0.0)
        assertEquals(7.25, measurements.getValue("睡眠时长").amount!!, 0.0)
    }

    @Test fun sessionPagesRespectOriginsTimesAndPermissionsAndSkipIncompleteWorkouts() = runBlocking {
        val announced = ExerciseSessionRecord(start, null, end, null, ExerciseSessionRecord.EXERCISE_TYPE_RUNNING,
            metadata = Metadata(id = "run", dataOrigin = origin))
        val unfinished = ExerciseSessionRecord(start, null, now.plusSeconds(10), null,
            ExerciseSessionRecord.EXERCISE_TYPE_WALKING, metadata = Metadata(id = "walk", dataOrigin = origin))
        val strength = ExerciseSessionRecord(start, null, end, null, ExerciseSessionRecord.EXERCISE_TYPE_STRENGTH_TRAINING,
            metadata = Metadata(id = "lift", dataOrigin = origin),
            segments = listOf(ExerciseSegment(start, end, ExerciseSegment.EXERCISE_SEGMENT_TYPE_BENCH_PRESS, 10)))
        var pages = 0
        var aggregates = 0
        val service = client { request ->
            if (request is ReadRecordsRequest<*>) {
                pages++
                when (request.pageToken) {
                    null -> ReadRecordsResponse(listOf(announced, unfinished), "more")
                    else -> ReadRecordsResponse(listOf(strength), null)
                }
            } else {
                val duration = ExerciseSessionRecord.EXERCISE_DURATION_TOTAL
                val distance = DistanceRecord.DISTANCE_TOTAL
                assertEquals(AggregateRequest(setOf(duration, distance), TimeRangeFilter.between(start, end),
                    setOf(origin)), request)
                aggregates++
                AggregationResult(mapOf(duration.metricKey to 1_750_000L),
                    mapOf(distance.metricKey to 5000.0), setOf(origin))
            }
        }
        val scope = setOf(exercise, HealthPermission.getReadPermission(DistanceRecord::class))
        val automatic = readHealthConnect(service, scope, false, now, zone)
        val run = automatic.entries.single()
        assertEquals("跑步", run.name)
        assertEquals(5.0, run.distance!!, 0.0)
        assertEquals(29.17, run.duration!!, 0.0)
        assertNull(run.burn)
        val preview = readHealthConnect(service, scope, true, now, zone)
        assertEquals(setOf("跑步", "卧推"), preview.entries.map { it.name }.toSet())
        assertEquals(4, pages)
        assertEquals(2, aggregates)
    }

    @Test fun failedMetricIsPartialWhilePermissionLossAndCancellationAbortAllReads() {
        val partial = runBlocking {
            readHealthConnect(client { throw IllegalStateException() }, setOf(scale), true, now, zone)
        }
        assertTrue(partial.partial)
        assertTrue(partial.entries.isEmpty())
        assertThrows(SecurityException::class.java) {
            runBlocking { readHealthConnect(client { throw SecurityException() }, setOf(scale), false, now, zone) }
        }
        assertThrows(CancellationException::class.java) {
            runBlocking { readHealthConnect(client { throw CancellationException() }, setOf(scale), false, now, zone) }
        }
    }
}
