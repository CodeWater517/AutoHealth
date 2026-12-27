package dev.autohealth.app

import androidx.room.Entity
import androidx.room.PrimaryKey
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalTime
import java.util.UUID

internal const val DEVICE_SOURCE = "Health Connect"

internal fun deviceId(metric: String, key: String): String =
    UUID.nameUUIDFromBytes("HealthConnect|$metric|$key".toByteArray()).toString()

internal fun deviceMeasurement(
    metric: String, value: Double, day: LocalDate, zone: String, key: String = day.toString(),
    time: LocalTime? = null
): Entry? {
    if (key.isBlank() || value !in 0.0..1e9) return null
    when (metric) {
        "心率", "静息心率", "瘦体重", "体重" -> if (value == 0.0) return null
        "血氧饱和度", "体脂率" -> if (value > 100) return null
        "步数" -> if (value % 1.0 != 0.0) return null
        "睡眠时长" -> if (value > 24) return null
        "心率变异性" -> Unit
        else -> return null
    }
    // Keep the identity used by the original manual import, including tombstones.
    return Entry(id = deviceId(metric, key), kind = Kind.Health, measure = metric, amount = value,
        name = if (metric == "心率") "日均心率" else metric, date = day, timezone = zone,
        measuredTime = time?.withSecond(0)?.withNano(0), source = DEVICE_SOURCE)
}

// Local-only evidence of the last device write. Never infer ownership from a label alone:
// the editor preserves the original source when a person changes a measurement.
@Entity
data class DeviceSnapshot(@PrimaryKey val id: String, val stamp: String)

internal fun Entry.deviceSnapshot() = DeviceSnapshot(id, deviceId(kind.wireName, toData().toString()))

data class DeviceCandidate(
    val entry: Entry,
    val previous: Entry? = null,
    val possibleDuplicate: Boolean = false
) {
    val isSegment get() = entry.kind == Kind.Training && !entry.isCardio
    val automatic get() = !isSegment && !possibleDuplicate
}

private fun Entry.couldDuplicate(other: Entry): Boolean {
    if (other.id == id || other.kind != kind || other.date != date) return false
    val a = measuredTime
    val b = other.measuredTime
    if (kind == Kind.Health) {
        return other.measure == measure && (a == null || b == null || a == b)
    }
    if (other.name != name || other.isCardio != isCardio) return false
    if (a == null || b == null) return true
    if (!isCardio) return a == b && sessionId != other.sessionId
    // Overlapping sessions can come from two companion apps tracking one activity.
    val end = a.toSecondOfDay() + requireNotNull(duration) * 60
    val otherEnd = b.toSecondOfDay() + requireNotNull(other.duration) * 60
    return a.toSecondOfDay() < otherEnd && b.toSecondOfDay() < end
}

internal fun deviceCandidate(
    incoming: Entry, old: StoredRecord?, snapshot: DeviceSnapshot?, peers: List<Entry>
): DeviceCandidate? {
    if (incoming.source != DEVICE_SOURCE || incoming.kind == Kind.Food) return null
    if (old != null) {
        if (old.deleted || old.rejected || old.remoteData != null || old.kind != incoming.kind.wireName) return null
        val prior = readEntry(old.id, old.kind, JSONObject(old.data))
        // A new phone or an older app install has no local proof. Leave that row alone.
        if (snapshot == null || prior.source != DEVICE_SOURCE || prior.deviceSnapshot() != snapshot ||
            prior.date != incoming.date || prior.timezone != incoming.timezone) return null
        // A newly limited permission scope must not erase known details of a workout.
        val update = incoming.copy(distance = incoming.distance ?: prior.distance, burn = incoming.burn ?: prior.burn)
        return if (prior == update) null else DeviceCandidate(update, prior)
    }
    return DeviceCandidate(incoming, possibleDuplicate = peers.any { incoming.couldDuplicate(it) })
}
