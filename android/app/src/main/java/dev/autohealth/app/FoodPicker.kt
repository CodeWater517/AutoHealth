package dev.autohealth.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONObject
import java.math.BigDecimal
import java.math.RoundingMode

@Composable
internal fun FoodShortcuts(draft: RecordDraft, entries: List<Entry>, filled: () -> Unit) {
    val focus = LocalFocusManager.current
    val history = remember(entries, draft["id"]) { mealHistory(entries, draft["id"]) }
    var picker by rememberSaveable { mutableStateOf("") }
    val detail = draft["foodDetail"]
    var plate by rememberSaveable(detail) { mutableStateOf("") }
    var pending by remember { mutableStateOf<MealFill?>(null) }
    fun applyMeal(fill: MealFill) {
        draft.applyMeal(fill)
        picker = ""
        pending = null
        filled()
    }
    fun choose(fill: MealFill) {
        if (draft.wouldReplaceMeal(fill)) pending = fill else applyMeal(fill)
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilledTonalButton(onClick = {
            focus.clearFocus()
            if (detail.isEmpty()) picker = "library"
            else {
                plate = JSONObject(detail).getJSONArray("items").toString()
                picker = "plate"
            }
        },
            shape = RoundedCornerShape(14.dp), modifier = Modifier.weight(1f).heightIn(min = 48.dp),
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)) {
            Icon(painterResource(R.drawable.card_food), null, tint = Active)
            Spacer(Modifier.width(6.dp))
            Text(if (detail.isEmpty() && draft.foodPortions().isEmpty()) "从食物库选择" else "调整食物和份量")
        }
        if (history.recent.isNotEmpty()) TextButton(onClick = { focus.clearFocus(); picker = "history" }) {
            Text("复用一餐")
        }
    }
    if (detail.isNotEmpty()) {
        val current = JSONObject(requireNotNull(draft.currentFoodDetail()))
        Text(current.detailStatus(), fontSize = 14.sp, color = Muted)
        if (!current.getBoolean("manualTotals")) current.optJSONObject("ranges")?.let {
            Text("估计 ${it.getJSONArray("amount").span()} kcal · 下方填写参考值", color = Muted, fontSize = 14.sp)
        }
    } else if (draft["foodSource"].startsWith(FOOD_SOURCE)) {
        val hint = if (draft.foodSource() == FOOD_SOURCE) "按份量估算"
            else "请核对营养值"
        Text(hint, fontSize = 14.sp, color = Muted)
    }
    when (picker) {
        "plate" -> PhotoMealReview(null, "", plate, onChange = { plate = it }, onClose = { picker = "" },
            onPick = { fill ->
                if (JSONObject(requireNotNull(draft.currentFoodDetail())).getBoolean("manualTotals") &&
                    draft.wouldReplaceMeal(fill)) pending = fill else applyMeal(fill)
            })
        "library" -> FoodPicker(draft.foodPortions(), history, onClose = { picker = "" }, onPick = ::choose)
        "history" -> MealHistoryPicker(history, onClose = { picker = "" }, onPick = ::choose)
    }
    pending?.let { fill ->
        AlertDialog(onDismissRequest = { pending = null }, title = { Text("替换已填的餐食？") },
            text = { Text("将用「${fill.name}」替换餐食名称、热量和营养素。保留已选餐次、日期和备注。",
                modifier = Modifier.verticalScroll(rememberScrollState())) },
            dismissButton = { TextButton(onClick = { pending = null }) { Text("取消") } },
            confirmButton = { TextButton(onClick = { applyMeal(fill) }) { Text("替换") } })
    }
}

@Composable
internal fun FoodMacroToggle(draft: RecordDraft, expanded: Boolean, toggle: () -> Unit) {
    val summary = listOf("protein" to "蛋白质", "carbs" to "碳水", "fat" to "脂肪").mapNotNull { (key, label) ->
        draft.number(key)?.let { "$label ${fmt(it)} g" }
    }.joinToString(" · ")
    if (summary.isNotEmpty() && !expanded) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(summary, color = Muted, fontSize = 14.sp, modifier = Modifier.weight(1f))
            TextButton(onClick = toggle, modifier = Modifier.semantics { contentDescription = "修改营养素" }) { Text("修改") }
        }
    } else TextButton(onClick = toggle) {
        Text(if (expanded) "收起营养素" else "填写营养素（可选）")
    }
}

@Composable
private fun MealHistoryPicker(history: MealHistory, onClose: () -> Unit, onPick: (MealFill) -> Unit) {
    var tab by rememberSaveable { mutableStateOf("最近") }
    PickerSheet("复用一餐", onClose) {
        if (history.frequent.isNotEmpty()) PickerTabs(listOf("最近", "常吃"), tab) { tab = it }
        val meals = if (tab == "常吃" && history.frequent.isNotEmpty()) history.frequent else history.recent
        LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false)) {
            items(meals, key = { it.id }) { row ->
                Column(Modifier.fillMaxWidth().clickable { onPick(row.asMealFill()) }.padding(12.dp)) {
                    Text(row.name, color = Ink, fontWeight = FontWeight.Medium)
                    Text(listOf("${row.date}", row.meal, row.valueLabel).filter { it.isNotBlank() }.joinToString(" · "),
                        color = Muted, fontSize = 14.sp)
                }
                HorizontalDivider(color = Rule)
            }
        }
    }
}

private val portionsSaver = Saver<List<FoodPortion>, String>(
    save = { items -> items.joinToString("、") { it.label } }, restore = ::parsePortions
)

@Composable
private fun FoodPicker(initial: List<FoodPortion>, history: MealHistory, onClose: () -> Unit, onPick: (MealFill) -> Unit) {
    var chosen by rememberSaveable(stateSaver = portionsSaver) { mutableStateOf(initial) }
    var query by rememberSaveable { mutableStateOf("") }
    var category by rememberSaveable { mutableStateOf("") }
    var reviewing by rememberSaveable { mutableStateOf(initial.isNotEmpty()) }
    var editing by rememberSaveable { mutableStateOf("") }
    var info by rememberSaveable { mutableStateOf(false) }
    val fill = remember(chosen) { chosen.takeIf { it.isNotEmpty() }?.estimate() }
    val catalog = remember(query, category, history) { searchFoods(query, category, history) }
    val catalogState = rememberLazyListState()
    val reviewState = rememberLazyListState()
    LaunchedEffect(query, category) { catalogState.scrollToItem(0) }
    fun update(portion: FoodPortion) {
        val index = chosen.indexOfFirst { it.food == portion.food }
        chosen = when {
            !portion.valid -> chosen.filterNot { it.food == portion.food }
            index < 0 -> chosen + portion
            else -> chosen.toMutableList().apply { set(index, portion) }
        }
        if (chosen.isEmpty()) reviewing = false
    }

    PickerSheet("食物库", onClose) {
        val focus = LocalFocusManager.current
        if (reviewing) {
            TextButton(onClick = { reviewing = false }) { Text("‹ 继续选食物") }
        } else {
            OutlinedTextField(query, { query = it.take(80); category = "" }, singleLine = true, placeholder = { Text("搜索食物或类别") },
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = "搜索食物" },
                shape = RoundedCornerShape(12.dp), trailingIcon = {
                    if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Default.Close, "清空搜索") }
                })
            if (query.isBlank()) PickerTabs(listOf("") + foodGroups.keys, category) {
                focus.clearFocus()
                category = it
            }
        }
        val visible = if (reviewing) chosen.map { it.food } else catalog
        LazyColumn(Modifier.fillMaxWidth().weight(1f), state = if (reviewing) reviewState else catalogState,
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (visible.isEmpty()) item {
                Text("没有匹配的食物。可换个名称，或返回手动填写。", Modifier.padding(12.dp), color = Muted)
            }
            items(visible, key = { it.name }) { food ->
                FoodRow(food, chosen.firstOrNull { it.food == food },
                    onEdit = { focus.clearFocus(); editing = food.name },
                    onChange = { focus.clearFocus(); update(it) })
            }
        }
        HorizontalDivider(color = Rule)
        if (fill != null) {
            val fits = fill.name.length <= MAX_MEAL_NAME
            if (!fits) Text("餐食名称超过 200 字，请减少食物或分开记录。", color = MaterialTheme.colorScheme.error)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).clip(RoundedCornerShape(10.dp))
                    .clickable { focus.clearFocus(); reviewing = !reviewing }.padding(6.dp)) {
                    Text("已选 ${chosen.size} 种" + if (reviewing) "" else "  ›", color = Active, fontWeight = FontWeight.Medium)
                    Text("约 ${fmt(requireNotNull(fill.kcal))} kcal", color = Ink, fontSize = 14.sp)
                }
                IconButton(onClick = { info = true }) { Icon(Icons.Default.Info, "估算说明", tint = Muted) }
                Button(onClick = { onPick(fill) }, enabled = fits) { Text("填入餐食") }
            }
        } else Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("点 ＋ 添加，点食物改份量。", color = Muted, fontSize = 14.sp, modifier = Modifier.weight(1f))
            TextButton(onClick = { info = true }) { Text("估算说明") }
        }
    }
    foodByName[editing]?.let { food ->
        val portion = chosen.firstOrNull { it.food == food } ?: FoodPortion(food)
        PortionDialog(portion, onClose = { editing = "" }, onPick = { update(it); editing = "" })
    }
    if (info) FoodReferences { info = false }
}

@Composable
private fun FoodRow(food: FoodPreset, chosen: FoodPortion?, onEdit: () -> Unit, onChange: (FoodPortion) -> Unit) {
    val next = chosen?.copy(quantity = chosen.quantity + BigDecimal.ONE) ?: FoodPortion(food)
    val portion = chosen ?: next
    val kcal = remember(portion) { fmt(requireNotNull(listOf(portion).estimate().kcal)) }
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
        .background(if (chosen != null) Wash else Color.Transparent).clickable(onClickLabel = "填写份量", onClick = onEdit)
        .padding(start = 10.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(food.name, color = Ink, fontWeight = FontWeight.Medium)
            val size = when {
                chosen == null -> "1${food.unit} ≈ ${food.size} ${food.metric} · "
                chosen.metric -> ""
                else -> "${portion.grams.short()} ${food.metric} · "
            }
            Text("$size$kcal kcal", color = Muted, fontSize = 13.sp)
        }
        if (chosen?.metric == true) {
            TextButton(onClick = onEdit, modifier = Modifier.semantics { contentDescription = "修改${food.name}份量" }) {
                Text("${chosen.quantity.short()} ${chosen.units}")
            }
            IconButton(onClick = { onChange(chosen.copy(quantity = BigDecimal.ZERO)) }) {
                Icon(Icons.Default.Close, "移除${food.name}", tint = Muted)
            }
        } else {
            if (chosen != null) {
                IconButton(onClick = { onChange(chosen.copy(quantity = chosen.quantity - BigDecimal.ONE)) },
                    modifier = Modifier.semantics { contentDescription = "减少${food.name}" }) {
                    Text("−", color = Active, fontSize = 22.sp)
                }
                Text("${chosen.quantity.short()}${chosen.units}", color = Active, fontWeight = FontWeight.Medium,
                    modifier = Modifier.clickable(onClick = onEdit).padding(vertical = 12.dp)
                        .semantics { contentDescription = "修改${food.name}份量" })
            }
            IconButton(onClick = { onChange(next) }, enabled = next.valid) {
                Icon(Icons.Default.Add, contentDescription = "添加${food.name}")
            }
        }
    }
}

@Composable
internal fun PortionDialog(
    portion: FoodPortion, onClose: () -> Unit, photo: PhotoFood? = null,
    onReview: ((FoodPortion, String) -> Unit)? = null, onPick: (FoodPortion) -> Unit = {}
) {
    val food = portion.food
    var metric by rememberSaveable(food.name) { mutableStateOf(portion.metric) }
    var value by rememberSaveable(food.name) { mutableStateOf(portion.quantity.short()) }
    val result = FoodPortion.parse(food, value, metric)
    var weighed by rememberSaveable(food.name) { mutableStateOf(photo?.basis == WEIGHED) }
    val basis = when {
        weighed && metric -> WEIGHED
        photo?.basis == PHOTO && photo.originalGrams?.compareTo(result?.grams ?: BigDecimal.ZERO) == 0 -> PHOTO
        else -> ADJUSTED
    }
    val count = if (!metric) value else result?.grams?.divide(food.size.toBigDecimal(), 2, RoundingMode.HALF_UP)?.short().orEmpty()
    val mass = if (metric) value else result?.grams?.short().orEmpty()
    AlertDialog(onDismissRequest = onClose, title = { Text(food.name) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("1 ${food.unit}约 ${food.size} ${food.metric}，填一项即可。", color = Muted)
                DraftTextField("数量（${food.unit}）", count, { metric = false; value = it },
                    keyboard = KeyboardType.Decimal, invalid = result == null && !metric)
                DraftTextField(if (food.metric == "ml") "容量（ml）" else "重量（g）", mass,
                    { metric = true; value = it }, keyboard = KeyboardType.Decimal, invalid = result == null && metric)
                if (onReview != null && metric) MeasuredWeight(weighed) { weighed = it }
                if (result == null) Text("请填正数，最多两位小数，换算后不超过 10000 ${food.metric}。", color = MaterialTheme.colorScheme.error)
                else if (onReview != null) {
                    val row = PhotoFood(food.name, result.grams, result, basis = basis)
                    val range = requireNotNull(listOf(row).nutrientRanges())
                    Text("${basisLabel(basis)} · ${range.getJSONArray("amount").span()} kcal", color = Ink)
                } else Text("约 ${fmt(requireNotNull(listOf(result).estimate().kcal))} kcal", color = Ink)
            }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("取消") } },
        confirmButton = { TextButton(enabled = result != null, onClick = {
            if (result != null) {
                if (onReview == null) onPick(result) else onReview(result, basis)
            }
        }) { Text("确定") } })
}

@Composable
private fun FoodReferences(onClose: () -> Unit) {
    AlertDialog(onDismissRequest = onClose, title = { Text("估算说明") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("按每 100 g 可食部分换算，饮品暂按 1 ml 约 1 g。碗、杯等为参考份量，按实际食用量调整。品牌、烹饪方式和用油量都会影响结果。")
                Text("USDA FoodData Central · SR Legacy，2018 年 4 月。")
                Text("衛生福利部食品藥物管理署 2026《食品營養成分資料集》10 月 5 日版。由 AutoHealth 选取、分组并换算。")
                Text("开放数据依政府资料开放授权条款第 1 版发布，遵守条款即可利用。https://data.gov.tw/license")
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("知道了") } })
}
