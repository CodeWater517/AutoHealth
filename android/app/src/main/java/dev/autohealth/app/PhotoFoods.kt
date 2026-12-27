package dev.autohealth.app

import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal

// Search aliases can be broad ("沙拉", "牛肉"). Only equivalent names are safe
// to resolve automatically. Other search hits remain explicit user choices.
private val photoAliases = mapOf(
    "白米饭" to "米饭", "白饭" to "米饭", "大米饭" to "米饭", "熟米饭" to "米饭",
    "西红柿" to "番茄", "番茄丁" to "番茄", "番茄碎" to "番茄", "青瓜" to "黄瓜", "红萝卜" to "胡萝卜",
    "水煮蛋" to "水煮鸡蛋", "白煮蛋" to "水煮鸡蛋", "白煮鸡蛋" to "水煮鸡蛋", "煮鸡蛋" to "水煮鸡蛋",
    "煮蛋" to "水煮鸡蛋", "煎蛋" to "煎鸡蛋", "荷包蛋" to "煎鸡蛋",
    "水煮西蓝花" to "水煮西兰花", "烤鸡胸" to "烤鸡胸肉", "白糖" to "白砂糖",
    "花生米（烤）" to "烤花生仁", "桔子" to "橘子", "白水" to "白开水"
)

internal data class PhotoFood(
    val name: String, val grams: BigDecimal?, val portion: FoodPortion?,
    val originalName: String? = name, val originalGrams: BigDecimal? = grams,
    val confidence: String? = null, val basis: String = if (grams == null) "unknown" else "photo"
) {
    val label get() = portion?.label ?: name + (grams?.let { " ${it.short()}g" } ?: "")

    fun select(food: FoodPreset): FoodPortion {
        if (portion?.food == food) return portion
        val mass = portion?.grams ?: grams
        return if (mass != null) FoodPortion(food, mass, true) else FoodPortion(food)
    }
}

internal fun readPhotoFoods(array: JSONArray): List<PhotoFood> {
    require(array.length() in 1..16)
    return List(array.length()) { index ->
        val row = array.getJSONObject(index)
        val name = row.getString("name").trim()
        require(name.isNotEmpty() && name.length <= 32)
        val grams = if (row.isNull("grams")) null else {
            val number = row.get("grams") as Number
            number.toString().toBigDecimal().stripTrailingZeros().also {
                require(it.signum() > 0 && it.scale() <= 2 && it <= BigDecimal(10000))
            }
        }
        val food = foodByName[photoAliases[name] ?: name]
        val trusted = row.getString("confidence") in setOf("high", "medium")
        val portion = if (trusted && food != null && grams != null) FoodPortion(food, grams, true) else null
        PhotoFood(name, grams, portion, confidence = row.getString("confidence"))
    }
}

// Keep independently editable portions until review ends. Merge duplicates only
// for the canonical single-record format used by history and the meal editor.
internal fun List<PhotoFood>.plateEstimate(): MealFill? {
    val portions = mapNotNull { it.portion }
    if (portions.isEmpty()) return null
    val unique = portions.groupBy { it.food }.map { (food, rows) ->
        rows.singleOrNull() ?: FoodPortion(food, rows.sumOf { it.grams }, true)
    }
    return unique.takeIf { it.all(FoodPortion::valid) }?.estimate()
}

internal fun List<PhotoFood>.reviewedMeal(): MealFill? {
    if (isEmpty()) return null
    val result = if (any { it.portion == null }) {
        MealFill(joinToString("、") { it.label }, null, null, null, null, "图片估算")
    } else plateEstimate()
    return result?.takeIf { it.name.length <= MAX_MEAL_NAME && size <= 32 }
        ?.copy(foodDetail = snapshot().toString())
}

internal fun List<PhotoFood>.saveRows(): String = JSONArray(map { it.itemJson(false) }).toString()

internal fun restoreRows(value: String): List<PhotoFood> {
    val rows = JSONArray(value)
    return List(rows.length()) {
        val row = rows.getJSONObject(it)
        val weight = row.optJSONArray("grams")?.get(1)?.toString()?.toBigDecimal()
        val portion = parsePortions(row.optString("portion")).singleOrNull()
            ?.takeIf { p -> p.food.reference == row.optString("foodId") }
        PhotoFood(row.getString("name"), weight, portion, row.optString("originalName").ifBlank { null },
            row.optString("originalGrams").toBigDecimalOrNull(), row.optString("confidence").ifBlank { null },
            row.getString("basis"))
    }
}
