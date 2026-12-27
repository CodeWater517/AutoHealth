package dev.autohealth.app

import java.math.BigDecimal
import java.math.RoundingMode

internal const val FOOD_SOURCE = "食物库估算"
internal const val MAX_MEAL_NAME = 200
private val quantityPattern = Regex("""(?:[0-9]{1,5}(?:\.[0-9]{0,2})?|\.[0-9]{1,2})""")

internal fun parseFoodQuantity(input: String): BigDecimal? {
    val text = input.trim().replace(',', '.')
    return text.takeIf { quantityPattern.matches(it) }?.toBigDecimal()
        ?.takeIf { it.signum() > 0 && it <= 10000.toBigDecimal() }
}

internal data class FoodPortion(
    val food: FoodPreset,
    val quantity: BigDecimal = BigDecimal.ONE,
    val metric: Boolean = false
) {
    val grams get() = if (metric) quantity else quantity * food.size.toBigDecimal()
    val valid get() = quantity.signum() > 0 && quantity.scale() <= 2 && grams <= 10_000.toBigDecimal()
    val units get() = if (metric) food.metric else food.unit
    val label get() = "${food.name} ${quantity.short()}$units"

    companion object {
        fun parse(food: FoodPreset, input: String, metric: Boolean): FoodPortion? {
            val quantity = parseFoodQuantity(input) ?: return null
            return FoodPortion(food, quantity, metric).takeIf { it.valid }
        }
    }
}

internal fun BigDecimal.short(): String = stripTrailingZeros().toPlainString()

// Keep the wire format as a single nutrition record. Only exact, complete preset
// labels can be opened again as portions. Other names always remain free text.
internal fun parsePortions(name: String): List<FoodPortion> {
    val portions = name.split("、").map { part ->
        val food = foodByName[part.substringBeforeLast(' ')] ?: return emptyList()
        val metric = part.endsWith(food.metric)
        val quantity = part.substringAfterLast(' ').removeSuffix(if (metric) food.metric else food.unit)
        val portion = FoodPortion.parse(food, quantity, metric) ?: return emptyList()
        if (portion.label != part) return emptyList()
        portion
    }
    return if (portions.distinctBy { it.food }.size == portions.size) portions else emptyList()
}

internal data class MealFill(
    val name: String, val kcal: Double?, val protein: Double?, val carbs: Double?, val fat: Double?,
    val source: String, val meal: String = "", val foodDetail: String? = null
) {
    val fields get() = mapOf(
        "name" to name, "amount" to kcal?.let(::fmt).orEmpty(), "protein" to protein?.let(::fmt).orEmpty(),
        "carbs" to carbs?.let(::fmt).orEmpty(), "fat" to fat?.let(::fmt).orEmpty()
    )
}

internal fun Entry.asMealFill() = MealFill(name, amount, protein, carbs, fat, source, meal, foodDetail)

internal fun List<FoodPortion>.estimate(): MealFill {
    require(isNotEmpty() && all { it.valid })
    // Round only the sum, so splitting a serving does not introduce rounding drift.
    fun total(per100g: (FoodPreset) -> Number) = sumOf {
        per100g(it.food).toString().toBigDecimal() * it.grams
    }.movePointLeft(2).setScale(1, RoundingMode.HALF_UP).toDouble()
    return MealFill(joinToString("、") { it.label }, total { it.kcal }, total { it.protein },
        total { it.carbs }, total { it.fat }, FOOD_SOURCE)
}

internal fun RecordDraft.foodPortions() =
    if (this["foodSource"].startsWith(FOOD_SOURCE)) parsePortions(this["name"]) else emptyList()

internal fun RecordDraft.foodSource(): String {
    val origin = this["foodSource"].ifBlank { "手动记录" }
    if (origin != FOOD_SOURCE) return origin
    val original = foodPortions().takeIf { it.isNotEmpty() }?.estimate()
    return if (original != null && original.fields.all { (key, value) -> this[key] == value }) origin
        else "食物库估算（已调整）"
}

internal fun RecordDraft.wouldReplaceMeal(fill: MealFill): Boolean {
    val fields = fill.fields
    if (fields.keys.all { this[it].isBlank() } || fields.all { (key, value) -> this[key] == value }) return false
    return fill.source != FOOD_SOURCE || foodSource() != FOOD_SOURCE
}

internal fun RecordDraft.applyMeal(fill: MealFill) {
    fill.fields.forEach { (key, value) -> update(key, value) }
    update("foodSource", fill.source)
    update("foodDetail", fill.foodDetail.orEmpty())
    if (this["meal"].isBlank()) update("meal", fill.meal)
}

internal data class MealHistory(val recent: List<Entry>, val frequent: List<Entry>)

internal fun mealHistory(entries: List<Entry>, editingId: String): MealHistory {
    val rows = entries.filter { it.kind == Kind.Food && it.id != editingId && it.name.isNotBlank() }
        .sortedWith(compareByDescending<Entry> { it.date }.thenByDescending { it.measuredTime })
    val meals = rows.groupBy { it.name.trim() }
    return MealHistory(
        recent = meals.values.take(12).map { it.first() },
        frequent = meals.values.filter { it.size > 1 }.sortedByDescending { it.size }.take(8).map { it.first() }
    )
}
