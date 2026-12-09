package dev.autohealth.app

internal fun parseSets(text: String): List<SetDetail>? {
    val lines = text.lines().filter { it.isNotBlank() }
    if (lines.size !in 1..500) return null
    return lines.map { line ->
        val parts = line.trim().split(Regex("[,，\\s]+"))
        if (parts.size !in 2..3) return null
        val weight = parts[0].toDoubleOrNull()?.takeIf { it in 0.0..1e9 } ?: return null
        val reps = parts[1].toIntOrNull()?.takeIf { it in 1..10000 } ?: return null
        val effort = if (parts.size == 3) {
            parts[2].toDoubleOrNull()?.takeIf { it in 0.0..10.0 && it * 2 % 1 == 0.0 } ?: return null
        } else null
        SetDetail(weight, reps, effort)
    }
}

internal fun List<SetDetail>.setText() = joinToString("\n") {
    "${fmt(it.weight)} ${it.reps}" + (it.rpe?.let { rpe -> " ${fmt(rpe)}" } ?: "")
}

internal val Entry.volume: Double?
    get() {
        if (setDetails.isNotEmpty()) return setDetails.sumOf { it.weight * it.reps }
        return (amount ?: return null) * (sets ?: return null) * (reps ?: return null)
    }
