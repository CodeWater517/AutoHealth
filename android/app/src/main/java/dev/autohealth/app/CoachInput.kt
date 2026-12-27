package dev.autohealth.app

import java.text.Normalizer
import java.time.LocalDate
import java.util.UUID

private val measurementUnits = mapOf(
    "kg" to setOf("kg", "公斤", "千克"), "cm" to setOf("cm", "厘米"),
    "次/分" to setOf("次/分", "bpm"), "ms" to setOf("ms", "毫秒"),
    "小时" to setOf("小时", "h")
)
private const val numberToken = """(\d{1,9}(?:\.\d{1,4})?)"""
private val measureInput = Regex("""([一-鿿]+?)[:为是]?$numberToken([a-z%/一-鿿]+)""")
private val timedInput = Regex("""([一-鿿]+?)(?:了)?$numberToken(?:分钟|min)(?:,?$numberToken(?:公里|千米|km))?""")
private val distanceFirst = Regex("""([一-鿿]+?)(?:了)?$numberToken(?:公里|千米|km),?(?:用时|用了|耗时)?$numberToken(?:分钟|min)""")
private val liftInput = Regex("""([一-鿿]+?)(?:$numberToken(?:公斤|千克|kg),?)?(\d{1,3})组,?(?:每组)?(\d{1,5})(?:次|个)""")
private val mealInput = Regex("""(早餐|午餐|晚餐|加餐|早饭|午饭|晚饭)(?:吃了|喝了|是|:)?(.+?)(?:,?(?:热量)?$numberToken(?:千卡|大卡|kcal))?""")
private val question = Regex("""[?？]|如何|建议|什么|是否|可以|多少|哪|怎么|应该|需要|能否|要不要|有没有|[吗呢吧]$""")
private val notAnEntry = Regex("""想|打算|不|没|计划|记录|取消|提醒|假如|如果|明天|昨|今天|前天|修改|改成|补充|漏了|还是|能吃|适合|推荐|帮我""")
private val timePrefixes = mapOf("今天" to 0L, "今日" to 0L, "昨天" to 1L, "昨日" to 1L, "前天" to 2L)
private val timeOfDay = Regex("^(早上|早晨|中午|晚上|上午|下午)")
private val spokenQuantity = Regex("""[零一二两三四五六七八九十百千万]+(?=公斤|千克|厘米|分钟|小时|公里|千米|组|次|个|根|碗|杯|份|片|块|包|瓶|勺|盘|盒|罐|串|条)""")
private fun String.compact() = Normalizer.normalize(this, Normalizer.Form.NFKC)
    .lowercase().replace(Regex("""\s+"""), "").removeSuffix("。")

// Common spoken units only. Leave large numbers, ranges and ambiguous spellings intact.
private fun String.digitCounts() = spokenQuantity.replace(this) { match ->
    val raw = match.value.replace('两', '二')
    fun digit(c: Char) = "零一二三四五六七八九".indexOf(c)
    when {
        raw.length == 1 && digit(raw.first()) >= 0 -> digit(raw.first()).toString()
        Regex("[一二三四五六七八九]?十[一二三四五六七八九]?").matches(raw) -> {
            val tens = if (raw.first() == '十') 1 else digit(raw.first())
            val units = if (raw.last() == '十') 0 else digit(raw.last())
            (10 * tens + units).toString()
        }
        else -> match.value
    }
}

// Deliberately narrow: anything ambiguous stays in conversation. Even a full
// match just opens the same editable form as the + button.
internal fun quickEntry(message: String, today: LocalDate = LocalDate.now()): Entry? {
    val input = message.compact().replace(Regex("^(?:帮我)?(?:记录一下|记一下|记录|记下)"), "")
        .removePrefix("我").replace(Regex("^昨晚"), "昨天晚上").replace(Regex("^今早"), "今天早上")
    val whenWord = timePrefixes.keys.find { input.startsWith(it) }
    val date = today.minusDays(timePrefixes[whenWord] ?: 0L)
    val body = input.removePrefix(whenWord.orEmpty()).removePrefix(",").removePrefix("我")
    val period = timeOfDay.find(body)?.value.orEmpty()
    val content = body.removePrefix(period).removePrefix(",").removePrefix("我")
    val source = "本机文字录入"
    if (content.isBlank() || question.containsMatchIn(content) || notAnEntry.containsMatchIn(content)) return null
    val text = content.digitCounts()
    measureInput.matchEntire(text.removePrefix("空腹"))?.destructured?.let { (name, raw, unit) ->
        val expected = measures[name] ?: return@let
        if (unit !in (measurementUnits[expected] ?: setOf(expected))) return null
        val amount = raw.toDouble()
        if (expected == "%" && amount > 100 || expected == "小时" && amount > 24 ||
            name == "步数" && amount % 1.0 != 0.0 ||
            amount == 0.0 && expected in setOf("kg", "cm", "次/分")) return null
        val notes = period + if (text.startsWith("空腹")) "空腹" else ""
        return Entry(kind = Kind.Health, name = name, measure = name, date = date, amount = amount, source = source, notes = notes)
    }
    val mealPrefix = if (content.startsWith("吃了") || content.startsWith("喝了")) when (period) {
        "早上", "早晨" -> "早餐"
        "中午" -> "午餐"
        "晚上" -> "晚餐"
        else -> ""
    } else ""
    // Keep food quantities in the user's own words. Do not infer macros or a brand from a nickname.
    mealInput.matchEntire(mealPrefix + content)?.destructured?.let { (meal, name, kcal) ->
        if (name.length !in 1..MAX_MEAL_NAME || name in setOf("吃了", "喝了", "吃", "是", ":") ||
            name.any { it in "。!！;" } || Regex("早餐|午餐|晚餐|加餐|早饭|午饭|晚饭|千卡|kcal|大卡|分钟|公里|\\d组|体重").containsMatchIn(name)) return null
        return Entry(kind = Kind.Food, name = name, meal = meal.replace('饭', '餐'), date = date,
            amount = kcal.toDoubleOrNull(), source = source)
    }
    fun timed(action: String, duration: String, distance: String): Entry? {
        val name = when (action) { "跑", "慢跑" -> "跑步"; "骑" -> "骑行"; else -> action }
        if (name !in exercises.getValue("有氧") || duration.toDouble() !in 0.1..1e6) return null
        return Entry(kind = Kind.Training, name = name, date = date, duration = duration.toDouble(),
            distance = distance.toDoubleOrNull(), source = source, sessionId = UUID.randomUUID().toString())
    }
    timedInput.matchEntire(text)?.destructured?.let { (name, time, km) -> return timed(name, time, km) }
    distanceFirst.matchEntire(text)?.destructured?.let { (name, km, time) -> return timed(name, time, km) }
    liftInput.matchEntire(text.removePrefix("做了"))?.destructured?.let { (name, amount, sets, reps) ->
        if (exercises.none { it.key != "有氧" && name in it.value } && name !in listOf("卧推", "深蹲")) return null
        if (sets.toInt() !in 1..500 || reps.toInt() !in 1..10000) return null
        return Entry(kind = Kind.Training, name = name, date = date, amount = amount.toDoubleOrNull(),
            sets = sets.toInt(), reps = reps.toInt(), source = source, sessionId = UUID.randomUUID().toString())
    }
    return null
}

private val extraFood = Regex("""(早餐|午餐|晚餐|加餐)?(?:还漏了|漏了|漏记了|还有|加上|加|补充)(半|\d+(?:\.\d+)?)(ml|毫升|克|g|.)(.+)""")

internal fun requestsEdit(text: String): Boolean {
    val input = text.compact()
    if (question.containsMatchIn(input) || Regex("不要|不用|没有|取消|假如|如果|计划|明天").containsMatchIn(input)) return false
    if (extraFood.matchEntire(input.digitCounts())?.groupValues?.get(4) in foodByName) return true
    return Regex("^(?:帮我)?(?:修改|更正|补充(?:记录|备注|午餐|晚餐|早餐|训练|体重)|备注:)|改成|改为|写错了|漏记了|漏了")
        .containsMatchIn(input)
}

// Only apply a single explicit correction to a user-selected record. A vague
// request is displayed beside the unchanged record for manual correction.
internal fun supplement(entry: Entry, message: String): Entry {
    val note = Regex("""(?:补充|添加)?备注[:：]\s*(.+)""").matchEntire(message.trim())?.groupValues?.get(1)
    if (note != null) {
        val combined = listOf(entry.notes, note).filter { it.isNotBlank() }.joinToString("\n")
        return if (combined.length <= 240) entry.copy(notes = combined) else entry
    }
    val input = message.compact()
    if (entry.kind == Kind.Food) {
        entry.withExtraPortion(input.digitCounts())?.let { return it }
    }
    if (entry.kind == Kind.Health) {
        val normalized = input.replace(Regex("^" + Regex.escape(entry.measure) + "改[成为]"), entry.measure)
        val draft = quickEntry(normalized)
        if (draft?.kind == Kind.Health && draft.measure == entry.measure && normalized.startsWith(entry.measure)) {
            return entry.copy(amount = draft.amount)
        }
    }
    val match = Regex("""(重量|负重|热量|时长|距离)改[成为]$numberToken([一-鿿a-z]+)""").matchEntire(input) ?: return entry
    val (field, raw, unit) = match.destructured
    val value = raw.toDouble()
    return when {
        entry.kind == Kind.Food && field == "热量" && unit in setOf("千卡","大卡","kcal") -> entry.copy(amount = value)
        entry.kind == Kind.Training && !entry.isCardio && entry.setDetails.isEmpty() &&
            field in setOf("重量","负重") && unit in measurementUnits.getValue("kg") -> entry.copy(amount = value)
        entry.kind == Kind.Training && field == "时长" && unit in setOf("分钟","min") &&
            value in 0.1..1e6 -> entry.copy(duration = value)
        entry.isCardio && field == "距离" && unit in setOf("公里","千米","km") -> entry.copy(distance = value)
        else -> entry
    }
}

// Recompute only a complete, unmodified library meal. A generic "牛奶", a
// mismatched unit or a manually corrected total needs a human choice.
private fun Entry.withExtraPortion(input: String): Entry? {
    if (source != FOOD_SOURCE) return null
    val match = extraFood.matchEntire(input) ?: return null
    val (mealName, quantity, unit, foodName) = match.destructured
    if (mealName.isNotBlank() && mealName != meal) return null
    val food = foodByName[foodName] ?: return null
    val units = when (unit) { "毫升" -> "ml"; "克" -> "g"; else -> unit }
    if (units != food.unit && units != food.metric) return null
    val portion = FoodPortion.parse(food, if (quantity == "半") "0.5" else quantity, units == food.metric) ?: return null
    val previous = parsePortions(name)
    if (previous.isEmpty() || previous.estimate().copy(meal = meal) != asMealFill().copy(foodDetail = null)) return null
    if (foodDetail != null) {
        val rows = restoreRows(org.json.JSONObject(foodDetail).getJSONArray("items").toString())
        val extra = PhotoFood(food.name, portion.grams, portion, null, null, basis = ADJUSTED)
        val updated = (rows + extra).reviewedMeal() ?: return null
        if (updated.kcal == null) return null
        return copy(name = updated.name, amount = updated.kcal, protein = updated.protein,
            carbs = updated.carbs, fat = updated.fat, foodDetail = updated.foodDetail)
    }
    val existing = previous.firstOrNull { it.food == food }
    val portions = if (existing == null) previous + portion else {
        val total = if (existing.metric == portion.metric) existing.copy(quantity = existing.quantity + portion.quantity)
            else FoodPortion(food, existing.grams + portion.grams, metric = true)
        if (!total.valid) return null
        previous.map { if (it == existing) total else it }
    }
    val fill = portions.estimate()
    if (fill.name.length > MAX_MEAL_NAME) return null
    return copy(name = fill.name, amount = fill.kcal, protein = fill.protein, carbs = fill.carbs, fat = fill.fat)
}
