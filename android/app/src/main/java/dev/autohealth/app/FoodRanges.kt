package dev.autohealth.app

import java.math.BigDecimal
import java.math.RoundingMode
import org.json.JSONArray
import org.json.JSONObject

// Version 1 uses deterministic portion scenarios, not statistical confidence.
// Recognition confidence affects matching only. Never infer a scale reading.
internal const val PHOTO = "photo"
internal const val ADJUSTED = "adjusted"
internal const val WEIGHED = "weighed"

internal fun basisLabel(basis: String) = when (basis) {
    PHOTO -> "照片估计"
    ADJUSTED -> "手动估计"
    WEIGHED -> "实测"
    else -> "份量未知"
}

internal fun PhotoFood.weights(): List<BigDecimal>? {
    val mass = portion?.grams ?: grams ?: return null
    val food = portion?.food
    val percent = when {
        basis == WEIGHED -> 0
        basis == ADJUSTED -> 10
        food == null -> 35
        food.unit == "勺" -> 40
        food in foodGroups.getValue("面点简餐") -> 35
        food.unit == "个" || food.unit == "根" -> 15
        food in foodGroups.getValue("主食") -> 20
        else -> 25
    }
    fun bound(p: Int) = (mass * p.toBigDecimal()).movePointLeft(2)
        .setScale(2, RoundingMode.HALF_UP).coerceIn(BigDecimal("0.01"), 10000.toBigDecimal())
    return listOf(bound(100 - percent), mass, bound(100 + percent))
}

private fun List<BigDecimal>.jsonNumbers() = JSONArray(map { it.toDouble() })

// Compute each end from the same per-100 g values as the reference. No rounding
// of component nutrients until the sum is complete.
internal fun List<PhotoFood>.nutrientRanges(): JSONObject? {
    val matched = mapNotNull { row -> row.portion?.let { it.food to requireNotNull(row.weights()) } }
    if (matched.isEmpty()) return null
    fun triple(value: (FoodPreset) -> Number) = (0..2).map { i ->
        matched.sumOf { (food, weights) -> value(food).toString().toBigDecimal() * weights[i] }
            .movePointLeft(2).setScale(1, RoundingMode.HALF_UP)
    }.jsonNumbers()
    return JSONObject().put("amount", triple { it.kcal }).put("protein", triple { it.protein })
        .put("carbs", triple { it.carbs }).put("fat", triple { it.fat })
}

internal fun PhotoFood.itemJson(includeRanges: Boolean) = JSONObject()
    .put("name", name).put("foodId", portion?.food?.reference).put("portion", portion?.label)
    .put("originalName", originalName).put("originalGrams", originalGrams?.toDouble())
    .put("confidence", confidence).put("basis", basis).put("grams", weights()?.jsonNumbers())
    .apply { if (includeRanges) put("ranges", listOf(this@itemJson).nutrientRanges()) }

internal fun List<PhotoFood>.snapshot(): JSONObject {
    val complete = all { it.portion != null }
    return JSONObject().put("v", 1).put("complete", complete).put("manualTotals", false)
        .put("items", JSONArray(map { it.itemJson(true) }))
        .apply { if (complete) put("ranges", nutrientRanges()) }
}

internal fun RecordDraft.currentFoodDetail(): String? {
    val raw = this["foodDetail"].ifBlank { return null }
    val detail = JSONObject(raw)
    val ranges = detail.optJSONObject("ranges")
    val manual = listOf("amount", "protein", "carbs", "fat").any {
        number(it) != ranges?.getJSONArray(it)?.getDouble(1)
    }
    return if (manual == detail.getBoolean("manualTotals")) raw
        else detail.put("manualTotals", manual).toString()
}

internal fun JSONArray.span(): String {
    val low = getDouble(0)
    val high = getDouble(2)
    return if (low == high) fmt(low) else "${fmt(low)}–${fmt(high)}"
}

internal fun JSONObject.macroSummary() = "蛋白质 ${getJSONArray("protein").span()} g · " +
    "碳水 ${getJSONArray("carbs").span()} g · 脂肪 ${getJSONArray("fat").span()} g"

internal fun JSONObject.detailStatus(): String {
    val items = getJSONArray("items")
    val missing = (0 until items.length()).count { !items.getJSONObject(it).has("foodId") }
    val status = if (missing > 0) "${missing} 项未匹配" else "${items.length()} 项已匹配"
    return status + if (getBoolean("manualTotals")) " · 整餐手填" else ""
}
