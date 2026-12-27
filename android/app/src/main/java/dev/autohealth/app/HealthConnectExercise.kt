package dev.autohealth.app

import androidx.health.connect.client.records.ExerciseSegment as Segment
import androidx.health.connect.client.records.ExerciseSessionRecord as Session
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import kotlin.math.round

internal fun cardioName(type: Int): String? = when (type) {
    Session.EXERCISE_TYPE_RUNNING -> "跑步"
    Session.EXERCISE_TYPE_RUNNING_TREADMILL -> "跑步机"
    Session.EXERCISE_TYPE_WALKING -> "步行"
    Session.EXERCISE_TYPE_HIKING -> "徒步"
    Session.EXERCISE_TYPE_BIKING -> "骑行"
    Session.EXERCISE_TYPE_BIKING_STATIONARY -> "动感单车"
    Session.EXERCISE_TYPE_ELLIPTICAL -> "椭圆机"
    Session.EXERCISE_TYPE_ROWING_MACHINE -> "划船机"
    Session.EXERCISE_TYPE_STAIR_CLIMBING -> "爬楼梯"
    Session.EXERCISE_TYPE_SWIMMING_OPEN_WATER, Session.EXERCISE_TYPE_SWIMMING_POOL -> "游泳"
    else -> null
}

// A generic bench press does not tell us whether a barbell or dumbbells were used.
private fun strengthName(type: Int): String? = when (type) {
    Segment.EXERCISE_SEGMENT_TYPE_BENCH_PRESS -> "卧推"
    Segment.EXERCISE_SEGMENT_TYPE_SQUAT -> "深蹲"
    Segment.EXERCISE_SEGMENT_TYPE_DEADLIFT -> "硬拉"
    Segment.EXERCISE_SEGMENT_TYPE_DUMBBELL_ROW -> "哑铃划船"
    Segment.EXERCISE_SEGMENT_TYPE_BARBELL_SHOULDER_PRESS -> "杠铃肩推"
    Segment.EXERCISE_SEGMENT_TYPE_PULL_UP -> "引体向上"
    Segment.EXERCISE_SEGMENT_TYPE_HIP_THRUST -> "臀推"
    Segment.EXERCISE_SEGMENT_TYPE_LAT_PULL_DOWN -> "高位下拉"
    Segment.EXERCISE_SEGMENT_TYPE_LUNGE -> "弓步蹲"
    Segment.EXERCISE_SEGMENT_TYPE_LEG_PRESS -> "腿举"
    Segment.EXERCISE_SEGMENT_TYPE_LEG_CURL -> "腿弯举"
    Segment.EXERCISE_SEGMENT_TYPE_LEG_EXTENSION -> "腿屈伸"
    Segment.EXERCISE_SEGMENT_TYPE_LATERAL_RAISE -> "侧平举"
    Segment.EXERCISE_SEGMENT_TYPE_DUMBBELL_LATERAL_RAISE -> "哑铃侧平举"
    Segment.EXERCISE_SEGMENT_TYPE_DUMBBELL_FRONT_RAISE -> "哑铃前平举"
    Segment.EXERCISE_SEGMENT_TYPE_FRONT_RAISE -> "前平举"
    Segment.EXERCISE_SEGMENT_TYPE_CRUNCH -> "卷腹"
    Segment.EXERCISE_SEGMENT_TYPE_SIT_UP -> "仰卧起坐"
    Segment.EXERCISE_SEGMENT_TYPE_ARM_CURL -> "弯举"
    Segment.EXERCISE_SEGMENT_TYPE_KETTLEBELL_SWING -> "壶铃摆动"
    Segment.EXERCISE_SEGMENT_TYPE_SHOULDER_PRESS -> "推肩"
    else -> null
}

private fun Duration.minutesForRecord(): Double? = (round(toMillis() / 600.0) / 100)
    .takeIf { it in 0.1..1e6 }

private fun Double?.measurement(precision: Int) = this?.takeIf { it in 0.0..1e9 }
    ?.let { round(it * precision) / precision }

private fun Instant.minute(zone: ZoneId) = atZone(zone).toLocalTime().withSecond(0).withNano(0)

internal fun Session.asCardio(
    zone: ZoneId, active: Duration?, kilometers: Double?, calories: Double?
): Entry? {
    val name = cardioName(exerciseType) ?: return null
    if (metadata.id.isBlank()) return null
    val elapsed = Duration.between(startTime, endTime)
    val duration = (active ?: segments.fold(elapsed) { remaining, segment ->
        if (segment.segmentType == Segment.EXERCISE_SEGMENT_TYPE_PAUSE)
            remaining.minus(Duration.between(segment.startTime, segment.endTime))
        else remaining
    }).takeIf { it <= elapsed }?.minutesForRecord() ?: return null
    val id = deviceId("运动", metadata.id)
    return Entry(id = id, kind = Kind.Training, name = name, date = startTime.atZone(zone).toLocalDate(),
        measuredTime = startTime.minute(zone), timezone = zone.id, duration = duration, sessionId = id,
        distance = kilometers.measurement(1000), burn = calories.measurement(10), source = DEVICE_SOURCE)
}

// The current SDK exposes repetitions but not the set index or load. Offer each known
// segment for manual review only. Never make up a weight or import the session as cardio.
internal fun Session.strengthSegments(zone: ZoneId): List<Entry> {
    if (metadata.id.isBlank() || exerciseType !in setOf(Session.EXERCISE_TYPE_STRENGTH_TRAINING,
            Session.EXERCISE_TYPE_WEIGHTLIFTING, Session.EXERCISE_TYPE_CALISTHENICS)) return emptyList()
    val session = deviceId("运动", metadata.id)
    return segments.mapNotNull { segment ->
        val name = strengthName(segment.segmentType) ?: return@mapNotNull null
        if (segment.repetitions !in 1..10_000 || segment.startTime < startTime ||
            segment.endTime > endTime || segment.endTime <= segment.startTime) return@mapNotNull null
        val id = deviceId("动作", "$session|${segment.startTime}")
        Entry(id = id, kind = Kind.Training, name = name, date = segment.startTime.atZone(zone).toLocalDate(),
            measuredTime = segment.startTime.minute(zone), timezone = zone.id, source = DEVICE_SOURCE,
            duration = Duration.between(segment.startTime, segment.endTime).minutesForRecord(),
            sessionId = session, sets = 1, reps = segment.repetitions, notes = "设备动作片段，按一组记录")
    }
}
