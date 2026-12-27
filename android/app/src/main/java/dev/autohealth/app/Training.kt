package dev.autohealth.app

internal fun parseSets(text: String, halfStep: Boolean = true): List<SetDetail>? {
    val lines = text.lines().filter { it.isNotBlank() }
    if (lines.size !in 1..500) return null
    return lines.map { line ->
        val parts = line.trim().split(Regex("[,，\\s]+"))
        if (parts.size !in 2..3) return null
        val weight = parts[0].toDoubleOrNull()?.takeIf { it in 0.0..1e9 } ?: return null
        val reps = parts[1].toIntOrNull()?.takeIf { it in 1..10000 } ?: return null
        val effort = if (parts.size == 3) {
            parts[2].toDoubleOrNull()?.takeIf { it in 0.0..10.0 && (!halfStep || it * 2 % 1 == 0.0) } ?: return null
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

private val strengthInputs = listOf("amount", "sets", "reps", "rpe", "details", "completed")
private val trainingInputs = strengthInputs + listOf("duration", "distance", "burn")

internal fun RecordDraft.hasTrainingValues() = trainingInputs.any { this[it].isNotBlank() }

internal fun RecordDraft.selectExercise(name: String, cardio: Boolean) {
    trainingInputs.forEach { update(it, "") }
    update("name", name)
    update("cardio", cardio.toString())
    update("variable", "false")
}

// A template can suggest numbers but never supply a measurement of today's effort or a completed set.
internal fun RecordDraft.useTraining(template: TrainingTemplate) {
    require(template.name == this["name"])
    strengthInputs.forEach { update(it, "") }
    if (template.duration != null) {
        update("duration", fmt(template.duration))
        update("distance", template.distance?.let(::fmt).orEmpty())
    } else {
        update("amount", template.amount?.let(::fmt).orEmpty())
        update("sets", template.sets?.toString().orEmpty())
        update("reps", template.reps?.toString().orEmpty())
        val rows = template.rows.ifEmpty { uniformSets() }
        // Switching out of set-by-set mode must not resurrect the planned count as completed.
        if (rows.isNotEmpty()) update("sets", "")
        update("variable", rows.isNotEmpty().toString())
        setTrainingRows(rows)
    }
}

private fun RecordDraft.uniformSets(): List<SetDetail> {
    val count = this["sets"].trim().toIntOrNull()?.takeIf { it in 1..500 } ?: return emptyList()
    val times = this["reps"].trim().toIntOrNull()?.takeIf { it in 1..10000 } ?: return emptyList()
    val weight = number("amount")?.takeIf { it in 0.0..1e9 } ?: return emptyList()
    val effort = if (this["rpe"].isBlank()) null else {
        number("rpe")?.takeIf { it in 0.0..10.0 && it * 2 % 1 == 0.0 } ?: return emptyList()
    }
    return List(count) { SetDetail(weight, times, effort) }
}

internal fun RecordDraft.changeSetMode(variable: Boolean) {
    if (variable && this["details"].isBlank()) setTrainingRows(uniformSets())
    update("variable", variable.toString())
}

// The wire format permits RPE outside the editor's 0.5 input step. Keep imported values intact.
internal fun RecordDraft.trainingRows() = parseSets(this["details"], halfStep = false).orEmpty()

internal fun RecordDraft.completedSets() = trainingRows().filterIndexed { i, _ -> this["completed"].getOrNull(i) == '1' }

internal fun RecordDraft.setTrainingRows(rows: List<SetDetail>, completed: String = "0".repeat(rows.size)) {
    require(rows.size <= 500 && completed.length == rows.size)
    update("details", rows.setText())
    update("completed", completed)
}

internal fun RecordDraft.toggleSet(index: Int) {
    val flags = this["completed"]
    if (index in flags.indices) update("completed", flags.replaceRange(index, index + 1, if (flags[index] == '1') "0" else "1"))
}

internal fun RecordDraft.replaceSet(index: Int, set: SetDetail?) {
    val rows = trainingRows().toMutableList()
    val flags = StringBuilder(this["completed"])
    when {
        index == rows.size && set != null && rows.size < 500 -> { rows.add(set); flags.append('0') }
        index !in rows.indices -> return
        set == null -> { rows.removeAt(index); flags.deleteCharAt(index) }
        else -> rows[index] = set
    }
    setTrainingRows(rows, flags.toString())
}
