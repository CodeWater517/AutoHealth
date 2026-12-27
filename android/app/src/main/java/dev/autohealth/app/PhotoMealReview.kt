package dev.autohealth.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun PhotoMealReview(
    image: IntakePhoto?, caption: String, plate: String, onChange: (String) -> Unit,
    onClose: () -> Unit, onPick: (MealFill) -> Unit
) {
    val rows = remember(plate) { restoreRows(plate) }
    val missing = rows.count { it.portion == null }
    val fill = remember(rows) { rows.reviewedMeal() }
    val totals = remember(rows) { rows.nutrientRanges() }
    var index by rememberSaveable { mutableIntStateOf(-1) }
    var foodName by rememberSaveable { mutableStateOf("") }
    var editingMass by rememberSaveable { mutableIntStateOf(-1) }
    val current = rows.getOrNull(index)
    val state = rememberLazyListState()
    fun edit(i: Int, food: String = "") {
        index = i
        foodName = food
    }
    PickerSheet("核对餐食", onClose) {
        LazyColumn(Modifier.fillMaxWidth().weight(1f), state = state) {
            item {
                if (image != null) ReferenceImage(image)
                if (caption.isNotBlank()) Text(caption, color = Muted, fontSize = 14.sp)
                Text("点名称换食物，点份量校正。范围按份量估算，不含未记录的油和酱料。",
                    Modifier.padding(vertical = 10.dp), color = Muted, fontSize = 14.sp)
            }
            itemsIndexed(rows) { i, row ->
                val portion = row.portion
                val item = remember(row) { listOf(row).nutrientRanges() }
                val weight = row.weights()
                val unit = portion?.food?.metric ?: "g"
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).clickable(onClickLabel = "选择食物") { edit(i) }
                        .padding(vertical = 12.dp)) {
                        Text(portion?.food?.name ?: row.name, color = Ink, fontWeight = FontWeight.Medium)
                        if (item == null) {
                            Text("去匹配 · 未计入", color = Active, fontSize = 13.sp)
                        } else {
                            Text("${item.getJSONArray("amount").span()} kcal · 蛋白质 ${item.getJSONArray("protein").span()} g",
                                color = Muted, fontSize = 13.sp)
                        }
                        if (weight != null) {
                            val bounds = if (weight.first() == weight.last()) "" else
                                " · ${weight.first().short()}–${weight.last().short()} $unit"
                            Text(basisLabel(row.basis) + bounds, fontSize = 13.sp, color = Muted)
                        }
                    }
                    TextButton(onClick = {
                        if (portion == null) editingMass = i else edit(i, portion.food.name)
                    }, modifier = Modifier.semantics { contentDescription = "修改${row.name}份量" }) {
                        Text(if (portion == null) row.grams?.let { "${it.short()} g" } ?: "填份量"
                            else "${portion.quantity.short()} ${portion.units}")
                    }
                    IconButton(onClick = { onChange(rows.filterIndexed { n, _ -> n != i }.saveRows()) }) {
                        Icon(Icons.Default.Close, "移除${row.name}", tint = Muted)
                    }
                }
                HorizontalDivider(color = Rule)
            }
            item { TextButton(enabled = rows.size < 32, onClick = { edit(rows.size) }) { Text("＋ 添加食物") } }
        }
        if (missing > 0) Text("${missing} 项未匹配。可保留明细，整餐营养待补。",
            fontSize = 14.sp, color = Muted)
        if (fill == null && rows.isNotEmpty()) Text("请减少份量或分开记录，餐名最多 200 字。",
            color = MaterialTheme.colorScheme.error, fontSize = 14.sp)
        if (totals != null) {
            val kcal = totals.getJSONArray("amount")
            Text((if (missing > 0) "已匹配小计" else "合计") + "  ${kcal.span()} kcal",
                color = Ink, fontWeight = FontWeight.SemiBold)
            Text(totals.macroSummary(), fontSize = 14.sp, color = Muted)
            if (missing == 0 && kcal.getDouble(0) != kcal.getDouble(2))
                Text("按参考值 ${fmt(kcal.getDouble(1))} kcal 统计", fontSize = 13.sp, color = Muted)
        }
        Button(onClick = { fill?.let(onPick) }, enabled = fill != null, modifier = Modifier.fillMaxWidth()) {
            Text(if (missing > 0) "保留明细，继续填写" else "填入餐食")
        }
    }
    rows.getOrNull(editingMass)?.let { row ->
        var value by rememberSaveable { mutableStateOf(row.grams?.short().orEmpty()) }
        val grams = parseFoodQuantity(value)
        var measured by rememberSaveable { mutableStateOf(row.basis == WEIGHED) }
        AlertDialog(onDismissRequest = { editingMass = -1 }, title = { Text(row.name) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    DraftTextField("重量（g）", value, { value = it }, keyboard = KeyboardType.Decimal, invalid = grams == null)
                    MeasuredWeight(measured) { measured = it }
                    Text(if (grams == null) "请填 0 到 10000 克之间的正数，最多两位小数。"
                        else "点食物名称匹配食物库后，才会计入合计。", color = Muted, fontSize = 14.sp)
                }
            },
            dismissButton = { TextButton(onClick = { editingMass = -1 }) { Text("取消") } },
            confirmButton = { TextButton(enabled = grams != null, onClick = {
                onChange(rows.toMutableList().apply { set(editingMass, row.copy(grams = grams, basis = when {
                    measured -> WEIGHED
                    row.basis == PHOTO && row.grams?.compareTo(grams ?: java.math.BigDecimal.ZERO) == 0 -> PHOTO
                    else -> ADJUSTED
                })) }.saveRows())
                editingMass = -1
            }) { Text("确定") } })
    }
    if (index >= 0) {
        val selected = foodByName[foodName]
        if (selected == null) {
            MatchFood(current, onClose = { edit(-1) }) { foodName = it.name }
        } else {
            PortionDialog(current?.select(selected) ?: FoodPortion(selected), onClose = { edit(-1) },
                photo = current, onReview = { portion, basis ->
                val updated = PhotoFood(selected.name, portion.grams, portion, current?.originalName,
                    current?.originalGrams, current?.confidence, basis)
                onChange(rows.toMutableList().apply {
                    if (index == size) add(updated) else set(index, updated)
                }.saveRows())
                edit(-1)
            })
        }
    }
}

@Composable
private fun MatchFood(row: PhotoFood?, onClose: () -> Unit, onPick: (FoodPreset) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val foods = remember(row, query) {
        if (query.isNotBlank() || row == null) searchFoods(query, "")
        else (searchFoods(row.name, "") + foodByName.values.filter {
            row.name.contains(it.name) || it.name.removePrefix("水煮") == row.name
        } + searchFoods("", "")).distinct()
    }
    val state = rememberLazyListState()
    LaunchedEffect(query) { state.scrollToItem(0) }
    PickerSheet(if (row == null) "添加食物" else "匹配${row.name}", onClose) {
        OutlinedTextField(query, { query = it.take(80) }, singleLine = true,
            placeholder = { Text("搜索食物或类别") }, modifier = Modifier.fillMaxWidth())
        LazyColumn(Modifier.fillMaxWidth().weight(1f), state = state) {
            if (foods.isEmpty()) item { Text("没有匹配项，可换个关键词或返回手填。", color = Muted) }
            items(foods, key = { it.name }) { food ->
                Row(Modifier.fillMaxWidth().clickable { onPick(food) }.padding(vertical = 16.dp)) {
                    Text(food.name, Modifier.weight(1f), color = Ink)
                    Text("${food.kcal} kcal / 100 g", color = Muted, fontSize = 14.sp)
                }
            }
        }
    }
}


@Composable
internal fun MeasuredWeight(checked: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { change(!checked) }, verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, onCheckedChange = change)
        Text("实测用量", color = Ink)
    }
}
