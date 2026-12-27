package dev.autohealth.app

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.HealthConnectFeatures
import androidx.health.connect.client.feature.ExperimentalFeatureAvailabilityApi
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.*
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.request.AggregateRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import kotlinx.coroutines.CancellationException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.round
import kotlin.reflect.KClass

internal val devicePermissions = linkedMapOf(
    WeightRecord::class to "体重", BodyFatRecord::class to "体脂率", LeanBodyMassRecord::class to "瘦体重",
    HeartRateRecord::class to "日均心率", RestingHeartRateRecord::class to "静息心率",
    OxygenSaturationRecord::class to "血氧饱和度", HeartRateVariabilityRmssdRecord::class to "心率变异性",
    StepsRecord::class to "步数", SleepSessionRecord::class to "睡眠时长",
    ExerciseSessionRecord::class to "运动", DistanceRecord::class to "距离",
    ActiveCaloriesBurnedRecord::class to "活动消耗"
).mapKeys { HealthPermission.getReadPermission(it.key) }

internal fun Set<String>.deviceLabels() = devicePermissions.filterKeys { it in this }.values.joinToString("、")

internal data class DeviceAccess(
    val available: Boolean = false, val granted: Set<String> = emptySet(),
    val backgroundSupported: Boolean = false, val backgroundGranted: Boolean = false
) {
    val readable get() = if (HealthPermission.getReadPermission(ExerciseSessionRecord::class) in granted) granted
        else granted - HealthPermission.getReadPermission(DistanceRecord::class) -
            HealthPermission.getReadPermission(ActiveCaloriesBurnedRecord::class)

    fun permits(scope: Set<String>, automatic: Boolean): Boolean =
        available && scope.isNotEmpty() && readable.containsAll(scope) &&
            (!automatic || backgroundSupported && backgroundGranted)
}

internal data class DeviceBatch(val entries: List<Entry>, val partial: Boolean = false)

internal interface DeviceReader {
    suspend fun access(): DeviceAccess
    suspend fun read(scope: Set<String>, manual: Boolean): DeviceBatch
}

internal class HealthConnectSource(private val context: Context) : DeviceReader {
    @OptIn(ExperimentalFeatureAvailabilityApi::class)
    override suspend fun access(): DeviceAccess {
        if (HealthConnectClient.getSdkStatus(context) != HealthConnectClient.SDK_AVAILABLE) return DeviceAccess()
        val client = HealthConnectClient.getOrCreate(context)
        val permissions = client.permissionController.getGrantedPermissions()
        val supported = client.features.getFeatureStatus(HealthConnectFeatures.FEATURE_READ_HEALTH_DATA_IN_BACKGROUND) ==
            HealthConnectFeatures.FEATURE_STATUS_AVAILABLE
        return DeviceAccess(available = true, granted = permissions.intersect(devicePermissions.keys),
            backgroundSupported = supported,
            backgroundGranted = HealthPermission.PERMISSION_READ_HEALTH_DATA_IN_BACKGROUND in permissions)
    }

    override suspend fun read(scope: Set<String>, manual: Boolean) =
        readHealthConnect(HealthConnectClient.getOrCreate(context), scope, manual, Instant.now(), ZoneId.systemDefault())
}

internal data class DeviceDay(val date: LocalDate, val start: Instant, val end: Instant)

internal fun deviceDays(now: Instant, zone: ZoneId): List<DeviceDay> {
    val today = now.atZone(zone).toLocalDate()
    return (0L..7L).map { offset ->
        val day = today.minusDays(offset)
        DeviceDay(day, day.atStartOfDay(zone).toInstant(), minOf(now, day.plusDays(1).atStartOfDay(zone).toInstant()))
    }.filter { it.start < it.end }
}

internal suspend fun readHealthConnect(
    client: HealthConnectClient, scope: Set<String>, manual: Boolean, now: Instant, zone: ZoneId
): DeviceBatch {
    val days = deviceDays(now, zone)
    val start = days.last().start
    val window = TimeRangeFilter.between(start, now)
    val output = mutableListOf<Entry>()
    var partial = false
    fun allowed(type: KClass<out Record>) = HealthPermission.getReadPermission(type) in scope

    // One provider or metric can be temporarily unavailable. Never suppress cancellation
    // or a withdrawal of access, and never replace a failed aggregate with zero.
    suspend fun <T> readPart(action: suspend () -> T): T? = try {
        action()
    } catch (e: CancellationException) {
        throw e
    } catch (e: SecurityException) {
        throw e
    } catch (_: Exception) {
        partial = true
        null
    }

    suspend fun <T : Record> latest(type: KClass<T>, metric: String, sample: (T) -> Pair<Instant, Double>) {
        if (!allowed(type)) return
        val page = readPart { client.readRecords(ReadRecordsRequest(type, timeRangeFilter = window,
            ascendingOrder = false)) } ?: return
        val found = mutableSetOf<LocalDate>()
        fun accept(row: T) {
            val (time, value) = sample(row)
            if (time < start || time >= now) return
            val local = time.atZone(zone)
            val day = local.toLocalDate()
            if (day in found) return
            val entry = deviceMeasurement(metric, value, day, zone.id, row.metadata.id, local.toLocalTime()) ?: return
            found.add(day)
            output.add(entry)
        }
        page.records.forEach(::accept)
        // A high-frequency sensor can fill a whole page in minutes. Fetch each missing
        // day directly rather than walking potentially thousands of pages of samples.
        if (page.pageToken != null) for (day in days.filterNot { it.date in found }) {
            readPart { client.readRecords(ReadRecordsRequest(type, TimeRangeFilter.between(day.start, day.end),
                ascendingOrder = false, pageSize = 1)) }?.records?.firstOrNull()?.let(::accept)
        }
    }
    latest(WeightRecord::class, "体重") { it.time to it.weight.inKilograms }
    latest(BodyFatRecord::class, "体脂率") { it.time to it.percentage.value }
    latest(LeanBodyMassRecord::class, "瘦体重") { it.time to it.mass.inKilograms }
    latest(RestingHeartRateRecord::class, "静息心率") { it.time to it.beatsPerMinute.toDouble() }
    latest(OxygenSaturationRecord::class, "血氧饱和度") { it.time to it.percentage.value }
    latest(HeartRateVariabilityRmssdRecord::class, "心率变异性") { it.time to it.heartRateVariabilityMillis }

    val heart = HeartRateRecord.BPM_AVG
    val steps = StepsRecord.COUNT_TOTAL
    val sleep = SleepSessionRecord.SLEEP_DURATION_TOTAL
    val daily = setOfNotNull(heart.takeIf { allowed(HeartRateRecord::class) },
        steps.takeIf { allowed(StepsRecord::class) }, sleep.takeIf { allowed(SleepSessionRecord::class) })
    if (daily.isNotEmpty()) for (day in days) {
        val totals = readPart { client.aggregate(AggregateRequest(metrics = daily,
            timeRangeFilter = TimeRangeFilter.between(day.start, day.end))) } ?: continue
        fun add(metric: String, amount: Double) {
            deviceMeasurement(metric, amount, day.date, zone.id)?.let { output.add(it) }
        }
        totals[heart]?.let { add("心率", it.toDouble()) }
        totals[steps]?.let { add("步数", it.toDouble()) }
        totals[sleep]?.let { add("睡眠时长", round(it.toMillis() / 36000.0) / 100) }
    }

    if (allowed(ExerciseSessionRecord::class)) {
        val duration = ExerciseSessionRecord.EXERCISE_DURATION_TOTAL
        val distance = DistanceRecord.DISTANCE_TOTAL
        val burn = ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL
        val metrics = setOfNotNull(duration, distance.takeIf { allowed(DistanceRecord::class) },
            burn.takeIf { allowed(ActiveCaloriesBurnedRecord::class) })
        var token: String? = null
        do {
            val page = readPart { client.readRecords(ReadRecordsRequest(ExerciseSessionRecord::class,
                timeRangeFilter = window, ascendingOrder = false, pageToken = token)) } ?: break
            for (session in page.records) {
                if (session.startTime < start || session.endTime > now || session.endTime <= session.startTime) continue
                if (cardioName(session.exerciseType) == null) {
                    if (manual) output.addAll(session.strengthSegments(zone))
                    continue
                }
                // Session stats belong to the same app and time range. A route is never requested.
                val totals = readPart { client.aggregate(AggregateRequest(metrics,
                    timeRangeFilter = TimeRangeFilter.between(session.startTime, session.endTime),
                    dataOriginFilter = setOf(session.metadata.dataOrigin))) }
                session.asCardio(zone, totals?.get(duration), totals?.get(distance)?.inKilometers,
                    totals?.get(burn)?.inKilocalories)?.let { output.add(it) }
            }
            token = page.pageToken
        } while (token != null)
    }
    return DeviceBatch(output.distinctBy { it.id }.sortedWith(healthMeasurementOrder), partial)
}
