package dev.autohealth.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.NumberFormat
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

private val dayFormat = DateTimeFormatter.ofPattern("yyyy年M月d日", Locale.CHINA)
private val fullDayFormat = DateTimeFormatter.ofPattern("yyyy年M月d日 EEEE", Locale.CHINA)
private val shortDayFormat = DateTimeFormatter.ofPattern("MM-dd", Locale.CHINA)
private val panelOutline = RoundedCornerShape(16.dp)
private val bodyMetrics = listOf("静息心率", "睡眠时长", "体重", "体脂率")
private val healthSummaryOrder = listOf("瘦体重", "腰围", "胸围", "臀围", "上臂围", "大腿围", "步数",
    "睡眠时长", "静息心率", "心率变异性", "血氧饱和度")
private val Entry.metricName: String get() = measure.ifBlank { "体重" }

private fun number(value: Double, decimals: Int = 2): String =
    NumberFormat.getNumberInstance(Locale.CHINA).apply { maximumFractionDigits = decimals }.format(value)

internal data class Total(val value: Double?, val partial: Boolean) {
    fun label(unit: String, decimals: Int = 2) = value?.let {
        "${number(it, decimals)} $unit" + if (partial) "（部分）" else ""
    } ?: "未记录"
}

internal fun List<Entry>.total(read: (Entry) -> Double?): Total {
    val values = mapNotNull(read)
    return Total(values.takeIf { it.isNotEmpty() }?.sum(), values.isNotEmpty() && values.size < size)
}

internal fun periodDates(today: LocalDate, days: Int) = (days - 1 downTo 0).map { today.minusDays(it.toLong()) }

@Composable
private fun SmallText(text: String, size: Int = 12) {
    Text(text, color = Muted, fontSize = size.sp, lineHeight = (size + 4).sp)
}

internal enum class CardSymbol(val drawable: Int, val background: Color) {
    Activity(R.drawable.card_activity, Wash),
    Pulse(R.drawable.card_pulse, Color(0xFFFCECEF)),
    Training(R.drawable.card_training, Color(0xFFF0EDFC)),
    Trend(R.drawable.card_trend, Wash),
    Food(R.drawable.card_food, Color(0xFFFAF1E7)),
    Goal(R.drawable.card_goal, Wash)
}

@Composable
internal fun CardTitle(title: String, symbol: CardSymbol) {
    Row(verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.size(26.dp).background(symbol.background, RoundedCornerShape(8.dp)),
            contentAlignment = Alignment.Center) {
            Icon(painterResource(symbol.drawable), contentDescription = null,
                modifier = Modifier.size(20.dp), tint = Color.Unspecified)
        }
        Text(title, color = Ink, fontSize = 17.sp, lineHeight = 23.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun Reading(value: Double?, unit: String) {
    Text(buildAnnotatedString {
        append(value?.let { number(it) } ?: "—")
        if (value != null) withStyle(SpanStyle(fontSize = 12.sp)) { append(" $unit") }
    }, color = Ink, fontSize = 23.sp, lineHeight = 27.sp, fontWeight = FontWeight.Bold)
}

@Composable
fun HomeScreen(entries: List<Entry>) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween) {
        Heading("AutoHealth")
        QuickAddButton()
    }
    val today = LocalDate.now()
    val todayHealth = remember(entries, today) {
        entries.filter { it.kind == Kind.Health && it.date == today && it.amount != null }
            .sortedWith(healthMeasurementOrder).distinctBy { it.metricName }.associateBy { it.metricName }
    }
    val body = bodyMetrics.mapNotNull { todayHealth[it] }
    val training = entries.filter { it.kind == Kind.Training }
    ActivityCard(today, todayHealth["步数"]?.amount, training.filter { it.date == today })
    if (body.isNotEmpty()) Panel {
        CardTitle("身体指标", CardSymbol.Pulse)
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            body.chunked(2).forEach { pair ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    pair.forEach { entry ->
                        Column(Modifier.weight(1f)) {
                            SmallText(entry.metricName, 13)
                            Reading(entry.amount, measures[entry.metricName].orEmpty())
                        }
                    }
                }
            }
        }
    }
    TrainingLoad(training, today)
}

private data class ActivityMetric(val name: String, val total: Total, val goal: Int, val unit: String, val color: Color, val end: Color)

@Composable
private fun ActivityCard(today: LocalDate, steps: Double?, workouts: List<Entry>) {
    val metrics = listOf(
        ActivityMetric("步数", Total(steps, false), 6000, "步", Series.steps, Color(0xFF67C5FF)),
        ActivityMetric("训练时长", workouts.total { it.duration }, 30, "分钟", Series.duration, Color(0xFFA59AFF)),
        ActivityMetric("训练消耗", workouts.total { it.burn }, 300, "kcal", Series.energy, Color(0xFFFFB457))
    )
    val met = metrics.count { (it.total.value ?: 0.0) >= it.goal }
    Panel {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CardTitle("今日活动", CardSymbol.Activity)
            Text(today.format(fullDayFormat), Modifier.weight(1f), color = Muted,
                fontSize = 12.sp, lineHeight = 16.sp, textAlign = TextAlign.End)
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.weight(1.3f), contentAlignment = Alignment.Center) {
                Box(Modifier.widthIn(max = 230.dp).fillMaxWidth().aspectRatio(1f),
                    contentAlignment = Alignment.Center) {
                    Canvas(Modifier.fillMaxSize().semantics { contentDescription = "今日活动目标进度" }) {
                        val scale = size.minDimension / 200f
                        metrics.forEachIndexed { index, metric ->
                            val radius = (83 - index * 19) * scale
                            val stroke = Stroke(width = 14 * scale, cap = StrokeCap.Round)
                            drawCircle(metric.color.copy(alpha = .12f), radius, center, style = stroke)
                            val angle = (360.0 * (metric.total.value ?: 0.0) / metric.goal)
                                .coerceIn(0.0, 360.0).toFloat()
                            if (angle > 0f) {
                                val gradient = Brush.linearGradient(listOf(metric.color, metric.end),
                                    center - Offset(radius, radius * .8f), center + Offset(radius, radius * .6f))
                                drawArc(gradient, -90f, angle, false, center - Offset(radius, radius),
                                    Size(radius * 2, radius * 2), style = stroke)
                            }
                        }
                    }
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("$met/3", color = Ink, fontWeight = FontWeight.Bold, fontSize = 24.sp)
                        SmallText("已达标")
                    }
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                metrics.forEach { metric ->
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                            Box(Modifier.size(8.dp).background(metric.color, CircleShape))
                            SmallText(metric.name)
                        }
                        val current = metric.total.value
                        val reached = current != null && current >= metric.goal
                        Text(buildAnnotatedString {
                            append(current?.let { "${number(it)} ${metric.unit}" } ?: "未记录")
                            withStyle(SpanStyle(fontSize = 12.sp, fontWeight = FontWeight.Normal)) {
                                append(" / 目标 ${number(metric.goal.toDouble())}")
                                if (current == null) append("\u00a0${metric.unit}")
                            }
                            if (reached) append(" ✓")
                        }, modifier = Modifier.semantics {
                            if (reached) stateDescription = "已达标"
                        }, color = Ink, fontSize = 16.sp, lineHeight = 21.sp, fontWeight = FontWeight.Bold)
                        if (metric.total.partial) SmallText("部分记录", 11)
                    }
                }
            }
        }
    }
}

@Composable
private fun TrainingLoad(entries: List<Entry>, today: LocalDate) {
    var days by rememberSaveable { mutableIntStateOf(7) }
    val dates = periodDates(today, days)
    val recent = entries.filter { it.date in dates }
    val strength = recent.filterNot { it.isCardio }
    val capacity = strength.total { it.volume }
    Panel {
        CardTitle("训练概览", CardSymbol.Training)
        PeriodSelector(days) { days = it }
        Row(Modifier.fillMaxWidth()) {
            Column(Modifier.weight(1.3f)) {
                SmallText("累计外部负重")
                Reading(capacity.value, "kg")
                if (capacity.partial) SmallText("部分记录", 11)
            }
            Column(Modifier.weight(1f)) {
                SmallText("训练天数")
                Reading(recent.map { it.date }.distinct().size.toDouble(), "天")
            }
        }
        if (days == 30) {
            val weeks = dates.groupBy { it.minusDays(it.dayOfWeek.value - 1L) }
            for (week in weeks.values) {
                val trainings = recent.filter { it.date in week }.map { it.date }.distinct().sorted()
                val volume = strength.filter { it.date in week }.total { it.volume }
                val range = "${week.first().format(shortDayFormat)} 至 ${week.last().format(shortDayFormat)}"
                Column {
                    PairLine(range, "${trainings.size} 天 · 外部负重 ${volume.label("kg")}")
                    if (trainings.isNotEmpty()) SmallText("训练日　" + trainings.joinToString("、") { it.format(shortDayFormat) }, 11)
                }
            }
        } else {
            DailyLoadBars(dates, strength)
        }
    }
}

@Composable
private fun DailyLoadBars(dates: List<LocalDate>, strength: List<Entry>) {
    val bars = dates.map { date -> strength.filter { it.date == date }.total { it.volume }.value }
    val peak = (bars.filterNotNull().maxOrNull() ?: 1.0).coerceAtLeast(1.0)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        dates.forEachIndexed { index, date ->
            val value = bars[index]
            Column(Modifier.weight(1f).semantics(mergeDescendants = true) {
                contentDescription = "$date " + (value?.let { "累计外部负重 ${number(it)} kg" } ?: "外部负重未记录")
            }, horizontalAlignment = Alignment.CenterHorizontally) {
                SmallText(value?.let { number(it) } ?: "—", 10)
                Box(Modifier.fillMaxWidth(.55f)
                    .height((32 * (value ?: 0.0) / peak).coerceAtLeast(1.0).dp)
                    .background(Series.load, RoundedCornerShape(topStart = 3.dp, topEnd = 3.dp)))
                SmallText("${date.dayOfMonth}日", 10)
            }
        }
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun DataScreen(
    entries: List<Entry>, tab: Kind, onTab: (Kind) -> Unit, onNew: (Kind, LocalDate) -> Unit,
    onEdit: (Entry) -> Unit, selectedDay: LocalDate?, setDay: (LocalDate) -> Unit,
    selectedMove: String, setMove: (String) -> Unit, initialTrendDays: Int = 7, evidenceGoal: String? = null
) {
    val today = LocalDate.now()
    val rows = remember(entries, tab) {
        val matching = entries.filter { it.kind == tab }
        if (tab == Kind.Health) matching.sortedWith(healthMeasurementOrder) else matching.sortedByDescending { it.date }
    }
    var metric by rememberSaveable(initialTrendDays) {
        mutableStateOf<String?>(if (initialTrendDays == 30) "体重" else null)
    }
    var trendDays by rememberSaveable(initialTrendDays) { mutableIntStateOf(initialTrendDays) }
    var showEvidence by rememberSaveable(evidenceGoal) { mutableStateOf(true) }
    var byMove by rememberSaveable { mutableStateOf(false) }
    var recordLimit by rememberSaveable(selectedMove) { mutableIntStateOf(4) }
    val top = remember { BringIntoViewRequester() }
    val scope = rememberCoroutineScope()
    val openMetric: (String?) -> Unit = { name ->
        metric = name
        scope.launch { top.bringIntoView() }
    }
    BackHandler(enabled = tab == Kind.Health && metric != null) { openMetric(null) }
    Row(Modifier.fillMaxWidth().bringIntoViewRequester(top), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween) {
        Heading("数据")
        QuickAddButton()
    }
    Row(Modifier.fillMaxWidth().selectableGroup()) {
        Kind.entries.forEach { kind ->
            val active = tab == kind
            Column(Modifier.weight(1f).selectable(active, role = Role.Tab) {
                metric = null
                onTab(kind)
            },
                horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.heightIn(min = 45.dp), contentAlignment = Alignment.Center) {
                    Text(kind.label, fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                        color = Ink, fontSize = 14.sp)
                }
                Box(Modifier.fillMaxWidth().height(if (active) 3.dp else 1.dp)
                    .background(if (active) Ink else Rule))
            }
        }
    }
    if (tab == Kind.Training) {
        if (showEvidence && evidenceGoal in listOf("增肌", "体能提升")) {
            TrainingEvidence(rows, today, cardio = evidenceGoal == "体能提升", onEdit = onEdit,
                onDismiss = { showEvidence = false })
        }
        TrainingMode(byMove) { byMove = it; recordLimit = 4 }
        if (byMove) TrainingByMove(rows, selectedMove, { setMove(it); recordLimit = 4 },
            recordLimit, { recordLimit += 4 }, { onNew(tab, today) }, onEdit)
        else {
            val day = selectedDay ?: rows.firstOrNull()?.date ?: today
            TrainingByDay(rows, day, setDay, { onNew(tab, day) }, onEdit)
        }
        return
    }
    if (tab == Kind.Health) {
        val selectedMetric = metric
        if (selectedMetric == null) {
            HealthSummary(rows) { name -> trendDays = 7; openMetric(name) }
        } else {
            TextButton(onClick = { openMetric(null) }) { Text("‹ 返回健康指标") }
            val history = rows.filter { it.metricName == selectedMetric }
            HealthTrend(history, today, selectedMetric, trendDays, { trendDays = it }, onEdit)
            SectionTitle("${selectedMetric}历史")
            HistoryList(history, onEdit, "暂无${selectedMetric}记录。")
        }
        return
    }
    val meals = rows.filter { it.date == today }
    Panel(tinted = true) {
        CardTitle("今日已记录热量", CardSymbol.Food)
        val known = meals.mapNotNull { it.amount }
        val pending = meals.size - known.size
        SummaryValue(if (known.isNotEmpty()) "${number(known.sum(), 1)} kcal" else "—")
        if (meals.isEmpty()) SmallText("今日暂无饮食记录")
            else if (pending > 0) SmallText("${pending} 条饮食待补热量")
        PairLine("蛋白质", meals.total { it.protein }.label("g", 1))
        PairLine("碳水化合物", meals.total { it.carbs }.label("g", 1))
        PairLine("脂肪", meals.total { it.fat }.label("g", 1))
    }
    if (rows.isNotEmpty()) Panel {
        SectionTitle("近 7 天营养")
        for (day in periodDates(today, 7).reversed()) {
            val logged = rows.filter { it.date == day }
            PairLine(day.toString().takeLast(5), logged.total { it.amount }.label("kcal", 1) +
                " · 蛋白 " + logged.total { it.protein }.label("g", 1))
        }
    }
    Primary("记录${tab.label}") { onNew(tab, today) }
    SectionTitle("${tab.label}历史")
    HistoryList(rows, onEdit)
}

@Composable
private fun HealthSummary(rows: List<Entry>, select: (String) -> Unit) {
    val latest = rows.filter { it.amount != null }.distinctBy { it.metricName }.associateBy { it.metricName }
    val weight = latest["体重"]
    val fat = latest["体脂率"]
    val sharedTime = weight?.takeIf { it.measuredTime != null && fat != null &&
        it.date == fat.date && it.measuredTime == fat.measuredTime }?.measurementLabel
    val primaryMetrics = listOf("体重", "体脂率")
    Panel(tinted = true) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            primaryMetrics.forEach { name ->
                val entry = latest[name]
                Column(Modifier.weight(1f).clickable(role = Role.Button, onClickLabel = "查看${name}趋势与历史") { select(name) }
                    .heightIn(min = 48.dp).padding(vertical = 4.dp)) {
                    Text("$name　›", color = Ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    if (entry == null) SmallText("暂无测量") else {
                        Reading(entry.amount, measures[name].orEmpty())
                        if (sharedTime == null) SmallText("测量时间　${entry.measurementLabel}", 11)
                    }
                }
            }
        }
        if (sharedTime != null) SmallText("测量时间　$sharedTime")
    }
    val otherMetrics = latest.keys - primaryMetrics.toSet()
    val ordered = healthSummaryOrder.filter { it in otherMetrics } + (otherMetrics - healthSummaryOrder.toSet()).sorted()
    if (ordered.isNotEmpty()) Panel {
        ordered.forEach { name ->
            val entry = latest.getValue(name)
            Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "查看${name}趋势与历史") { select(name) }
                .heightIn(min = 48.dp).padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(name, color = Ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    SmallText("测量时间　${entry.measurementLabel}", 11)
                }
                Text("${entry.valueLabel}　›", color = Ink, fontSize = 15.sp)
            }
        }
    }
}

@Composable
private fun SummaryValue(value: String) {
    Text(value, color = Ink, fontSize = 32.sp, fontWeight = FontWeight.Bold, lineHeight = 38.sp)
}

@Composable
private fun HealthTrend(rows: List<Entry>, today: LocalDate, metric: String,
                        days: Int, setDays: (Int) -> Unit, onEdit: (Entry) -> Unit) {
    var dateMenu by remember { mutableStateOf(false) }
    var chosenDate by rememberSaveable(metric, days) { mutableStateOf<String?>(null) }
    val dates = periodDates(today, days)
    val byDate = rows.filter { it.date in dates }.groupBy { it.date }
    val points = dates.map { date -> date to byDate[date]?.firstNotNullOfOrNull { it.amount } }
    val selected = chosenDate?.let(LocalDate::parse)?.takeIf { it in dates }
    Panel {
        CardTitle("${metric}趋势", CardSymbol.Trend)
        PeriodSelector(days, setDays)
        SmallText("已记录 ${points.count { it.second != null }} 天")
        LinePlot(points, metric, measures[metric].orEmpty(), Series.health(metric), selected) { chosenDate = it.toString() }
        Box {
            TextButton(onClick = { dateMenu = true }) {
                Text(selected?.let { "${it.format(dayFormat)} · 查看原始记录" } ?: "选择日期查看原始记录")
                Icon(Icons.Default.ArrowDropDown, null, Modifier.size(18.dp))
            }
            DropdownMenu(dateMenu, { dateMenu = false }, modifier = Modifier.heightIn(max = 320.dp)) {
                dates.asReversed().forEach { date ->
                    val count = byDate[date]?.size ?: 0
                    DropdownMenuItem(text = {
                        Text("${date.format(dayFormat)} · " + if (count == 0) "无记录" else "${count} 条记录")
                    }, onClick = { chosenDate = date.toString(); dateMenu = false })
                }
            }
        }
        if (selected != null) {
            val records = byDate[selected].orEmpty()
            if (records.isEmpty()) SmallText("这一天没有${metric}记录。")
            if (records.count { it.amount != null } > 1) SmallText("图中显示当天最后一次测量")
            records.forEach { entry ->
                key(entry.id) {
                    EntryDetail(entry)
                    TextButton(onClick = { onEdit(entry) }) { Text("修改记录") }
                }
            }
        }
    }
}

@Composable
private fun LinePlot(points: List<Pair<LocalDate, Double?>>, label: String, unit: String,
                     seriesColor: Color, selected: LocalDate? = null, onSelect: ((LocalDate) -> Unit)? = null) {
    val values = points.mapNotNull { it.second }
    if (values.isEmpty()) {
        SmallText("暂无可绘制的记录", 13)
        return
    }
    val low = values.min()
    val high = values.max()
    val description = points.filter { it.second != null }.joinToString("，", prefix = "$label，") {
        "${it.first} ${number(it.second!!)} $unit"
    }
    Column(Modifier.fillMaxWidth().semantics { contentDescription = description }) {
        Row(Modifier.fillMaxWidth().height(68.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.widthIn(min = 36.dp).fillMaxHeight().padding(top = 3.dp, bottom = 4.dp, end = 4.dp)) {
                Text(number(high), Modifier.align(if (high == low) Alignment.CenterStart else Alignment.TopStart),
                    color = Muted, fontSize = 10.sp)
                if (high != low) Text(number(low), Modifier.align(Alignment.BottomStart), color = Muted, fontSize = 10.sp)
            }
            val taps = if (onSelect == null) Modifier else Modifier.pointerInput(points, onSelect) {
                detectTapGestures { tap ->
                    val position = (tap.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                    onSelect(points[(position * points.lastIndex).roundToInt()].first)
                }
            }
            Canvas(Modifier.weight(1f).fillMaxHeight().padding(end = 8.dp).then(taps)) {
                val top = size.height / 6
                val bottom = size.height * .85f
                val mid = (top + bottom) / 2
                listOf(top, mid, bottom).forEach { y ->
                    drawLine(Rule, Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
                }
                var previous: Offset? = null
                points.forEachIndexed { index, point ->
                    val x = size.width * index / (points.size - 1).coerceAtLeast(1)
                    if (point.first == selected) {
                        drawLine(seriesColor.copy(alpha = .45f), Offset(x, top), Offset(x, bottom), 2.dp.toPx())
                    }
                    val v = point.second
                    if (v == null) previous = null else {
                        val y = if (high == low) mid else bottom - ((v - low) / (high - low)).toFloat() * (bottom - top)
                        val dot = Offset(x, y)
                        previous?.let { drawLine(seriesColor, it, dot, 3.dp.toPx(), StrokeCap.Round) }
                        drawCircle(seriesColor, 3.5.dp.toPx(), dot)
                        if (point.first == selected) drawCircle(seriesColor, 6.dp.toPx(), dot,
                            style = Stroke(width = 1.5.dp.toPx()))
                        previous = dot
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            SmallText(points.first().first.format(shortDayFormat), 11)
            SmallText(unit, 11)
            SmallText(points.last().first.format(shortDayFormat), 11)
        }
    }
}

@Composable
private fun TrainingEvidence(rows: List<Entry>, today: LocalDate, cardio: Boolean,
                             onEdit: (Entry) -> Unit, onDismiss: () -> Unit) {
    val start = today.minusDays(29)
    val records = rows.filter { it.date in start..today && it.isCardio == cardio }
    val byDate = records.groupBy { it.date }
    val type = if (cardio) "有氧训练" else "力量训练"
    var openDay by rememberSaveable(cardio) { mutableStateOf<String?>(null) }
    Panel {
        CardTitle("近 30 天${type}记录", CardSymbol.Training)
        SmallText("${start.format(shortDayFormat)} 至 ${today.format(shortDayFormat)} · ${byDate.size} 天 · ${records.size} 条")
        if (cardio && records.isNotEmpty()) PairLine("累计有氧时长", records.total { it.duration }.label("分钟"))
        TextButton(onClick = onDismiss) { Text("返回常规训练") }
        if (records.isEmpty()) SmallText("这段时间还没有${type}记录。")
        byDate.forEach { (day, group) ->
            val open = openDay == day.toString()
            Column {
                Row(Modifier.fillMaxWidth().clickable(role = Role.Button) {
                    openDay = if (open) null else day.toString()
                }.semantics { stateDescription = if (open) "已展开" else "已收起" }
                    .heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(day.format(dayFormat), Modifier.weight(1f), color = Ink, fontSize = 14.sp)
                    SmallText("${group.size} 条  ${if (open) "▾" else "▸"}")
                }
                if (open) group.forEach { entry ->
                    key(entry.id) {
                        EntryDetail(entry)
                        TextButton(onClick = { onEdit(entry) }) { Text("修改记录") }
                    }
                }
            }
        }
    }
}

@Composable
private fun TrainingMode(byMove: Boolean, change: (Boolean) -> Unit) {
    SegmentedTabs(listOf("按日期", "按动作"), if (byMove) 1 else 0) { change(it == 1) }
}

@Composable
private fun PeriodSelector(days: Int, setDays: (Int) -> Unit) {
    SegmentedTabs(listOf("近 7 天", "近 30 天"), if (days == 30) 1 else 0) { setDays(if (it == 1) 30 else 7) }
}

@Composable
internal fun SegmentedTabs(labels: List<String>, activeIndex: Int, change: (Int) -> Unit) {
    val outer = RoundedCornerShape(12.dp)
    Row(Modifier.fillMaxWidth().background(Wash, outer).padding(3.dp).selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        labels.forEachIndexed { index, title ->
            val selected = index == activeIndex
            val shape = RoundedCornerShape(10.dp)
            Box(Modifier.weight(1f).clip(shape)
                .then(if (selected) Modifier.background(Color.White).border(1.dp, Rule, shape) else Modifier)
                .selectable(selected, role = Role.Tab) { change(index) }
                .heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
                Text(title, color = Ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun KpiPair(first: Pair<String, String>, second: Pair<String, String>) {
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(first, second).forEach { (label, value) ->
            Column(Modifier.weight(1f).fillMaxHeight().background(Wash, RoundedCornerShape(13.dp))
                .padding(12.dp)) {
                SmallText(label)
                Text(value, color = Ink, fontSize = 19.sp, lineHeight = 24.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun TrainingByDay(rows: List<Entry>, day: LocalDate, setDay: (LocalDate) -> Unit,
                          add: () -> Unit, onEdit: (Entry) -> Unit) {
    var showPicker by rememberSaveable { mutableStateOf(false) }
    PickerTrigger("训练日期", day.format(dayFormat), true) { showPicker = true }
    if (showPicker) DayPicker(day, rows.map { it.date }.toSet(), { setDay(it); showPicker = false }, { showPicker = false })
    val group = rows.filter { it.date == day }
    KpiPair("训练时长" to group.total { it.duration }.label("分钟"), "记录消耗" to group.total { it.burn }.label("kcal"))
    Panel {
        PairLine("当日记录", "${group.size} 条")
        PairLine("累计外部负重", group.filterNot { it.isCardio }.total { it.volume }.label("kg"))
    }
    Primary(if (day < LocalDate.now()) "补录 ${day.monthValue}月${day.dayOfMonth}日训练" else "记录训练", add)
    SectionTitle("当日训练")
    if (group.isEmpty()) Panel { SmallText("这一天还没有训练记录。", 14) }
    group.forEach { entry ->
        key(entry.id) { HistoryRecord(entry, entry.name, entry.valueLabel, true, onEdit, showDate = false) }
    }
}

@Composable
private fun TrainingByMove(rows: List<Entry>, selected: String, setMove: (String) -> Unit,
                           limit: Int, more: () -> Unit, add: () -> Unit, onEdit: (Entry) -> Unit) {
    val names = rows.map { it.name }.distinct()
    if (names.isEmpty()) {
        Panel { SmallText("保存第一条训练后即可比较动作表现。", 14) }
        Primary("记录训练", add)
        return
    }
    var showPicker by rememberSaveable { mutableStateOf(false) }
    val name = selected.takeIf { it in names } ?: names.first()
    val records = rows.filter { it.name == name }
    val aerobic = records.first().isCardio
    val unit = if (aerobic) "分钟" else "kg"
    PickerTrigger("训练动作", name, false) { showPicker = true }
    if (showPicker) ExercisePicker(names, name, { setMove(it); showPicker = false }, { showPicker = false }, rows)
    val best = records.mapNotNull { if (aerobic) it.duration else it.setDetails.maxOfOrNull { s -> s.weight } ?: it.amount }.maxOrNull()
    KpiPair((if (aerobic) "最长时长" else "最高负重") to (best?.let { "${number(it)} $unit" } ?: "未记录"),
        "累计记录" to "${records.size} 条")
    val recent = records.take(8).asReversed()
    Panel {
        CardTitle(if (aerobic) "单次时长" else "单次累计外部负重", CardSymbol.Trend)
        SmallText("最近 ${recent.size} 条", 11)
        LinePlot(recent.map { it.date to if (aerobic) it.duration else it.volume }, name, unit,
            if (aerobic) Series.duration else Series.load)
    }
    Primary("记录训练", add)
    SectionTitle("动作记录")
    records.take(limit).forEach { entry ->
        key(entry.id) {
            val value = if (aerobic) entry.duration else entry.volume
            val suffix = if (aerobic) "分钟" else "kg 累计外部负重"
            HistoryRecord(entry, entry.date.toString(), value?.let { "${number(it)} $suffix" } ?: "未记录",
                true, onEdit)
        }
    }
    if (records.size > limit) TextButton(onClick = more) { Text("查看更多记录", color = Ink) }
}

@Composable
private fun HistoryList(rows: List<Entry>, edit: (Entry) -> Unit,
                        emptyMessage: String = "暂无记录，可以在上方添加第一条。") {
    if (rows.isEmpty()) Panel { SmallText(emptyMessage, 14) }
    rows.forEach { entry ->
        val date = if (entry.kind == Kind.Health) entry.measurementLabel else entry.date.toString()
        key(entry.id) { HistoryRecord(entry, entry.name, "$date　${entry.valueLabel}", false, edit) }
    }
}

@Composable
private fun HistoryRecord(entry: Entry, title: String, summary: String, inline: Boolean,
                          onEdit: (Entry) -> Unit, showDate: Boolean = true) {
    var open by rememberSaveable(entry.id) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().background(Color.White, panelOutline)
        .border(1.dp, Rule, panelOutline)) {
        Row(Modifier.fillMaxWidth().clip(panelOutline)
            .clickable(role = Role.Button) { open = !open }
            .semantics { stateDescription = if (open) "已展开" else "已收起" }
            .heightIn(min = 52.dp).padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(if (open) "▾" else "▸", color = Ink, fontSize = 14.sp)
            if (inline) {
                Text(title, if (showDate) Modifier else Modifier.weight(1f), color = Ink,
                    fontSize = 15.sp, fontWeight = FontWeight.Bold)
                Text(summary, if (showDate) Modifier else Modifier.weight(1.4f), color = Muted,
                    fontSize = 13.sp, textAlign = if (showDate) TextAlign.Start else TextAlign.End)
            } else Column(Modifier.weight(1f)) {
                Text(title, color = Ink, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                SmallText(summary)
            }
        }
        if (open) Column(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 4.dp)) {
            EntryDetail(entry, showDate)
            TextButton(onClick = { onEdit(entry) }) { Text("修改记录", color = Ink) }
        }
    }
}
