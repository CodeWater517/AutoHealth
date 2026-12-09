package dev.autohealth.app

import android.app.DatePickerDialog
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.mapSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.Period

internal val profileKeys = listOf("name", "height_cm", "birthday", "gender", "work_activity")

@Composable
internal fun BodyProfileEditor(saved: Map<String, String>, onSave: (Map<String, String>) -> Unit) {
    val draft = rememberSaveable(saver = mapSaver(
        save = { fields -> fields.toMap() },
        restore = { fields -> fields.mapValues { it.value as String }.toList().toMutableStateMap() }
    )) { saved.toList().toMutableStateMap() }
    val height = draft.getValue("height_cm").trim()
    val value = height.toBigDecimalOrNull()
    val valid = height.isEmpty() || (value != null && value.signum() > 0 && value.toDouble() <= 400 &&
        value.stripTrailingZeros().scale() <= 1 && value.toDouble().isFinite())
    val context = LocalContext.current
    val today = LocalDate.now()
    Heading("编辑身体档案")
    Panel {
        SectionTitle("基本资料")
        DraftTextField("昵称", draft.getValue("name"), { draft["name"] = it.take(200) })
        DraftTextField("身高（cm）", height, { draft["height_cm"] = it }, keyboard = KeyboardType.Decimal, invalid = !valid)
        if (!valid) Text("请输入 0 至 400 之间的正数，最多一位小数", color = Muted, fontSize = 12.sp)
        val birthday = draft.getValue("birthday")
        PickerTrigger("出生日期", birthday.ifBlank { "未填写" }, true) {
            val initial = if (birthday.isEmpty()) today else runCatching { LocalDate.parse(birthday) }.getOrDefault(today)
            DatePickerDialog(context, { _, year, month, day ->
                draft["birthday"] = LocalDate.of(year, month + 1, day).toString()
            }, initial.year, initial.monthValue - 1, initial.dayOfMonth).apply {
                datePicker.maxDate = System.currentTimeMillis()
                show()
            }
        }
        if (birthday.isNotEmpty()) TextButton(onClick = { draft["birthday"] = "" }) { Text("清除出生日期") }
        OptionField("性别", draft.getValue("gender"), listOf("", "女", "男", "其他", "不便透露")) { draft["gender"] = it }
        OptionField("工作时主要怎样活动？", draft.getValue("work_activity"),
            listOf("", "以久坐为主", "以站立为主", "经常走动", "长时间步行", "体力劳动为主", "多种活动交替", "不适用")) { draft["work_activity"] = it }
    }
    Button(onClick = {
        onSave(draft.mapValues { it.value.trim() } + ("height_cm" to value?.let { fmt(it.toDouble()) }.orEmpty()))
    }, enabled = valid, modifier = Modifier.fillMaxWidth()) { Text("保存档案") }
}

@Composable
internal fun BodyProfileFacts(profile: Map<String, String>) {
    val birthday = profile.getValue("birthday").takeIf { it.isNotEmpty() }?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
    FactGrid(listOf("身高" to profile.getValue("height_cm").takeIf { it.isNotEmpty() }?.let { "$it cm" },
        "年龄" to birthday?.let { "${Period.between(it, LocalDate.now()).years} 岁" },
        "性别" to profile["gender"], "工作日活动方式" to profile["work_activity"]))
}

@Composable
private fun FactGrid(facts: List<Pair<String, String?>>) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        facts.chunked(2).forEach { pair ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                pair.forEach { (label, value) ->
                    Column(Modifier.weight(1f), horizontalAlignment = Alignment.Start) {
                        Text(label, color = Muted, fontSize = 12.sp)
                        Text(value.orEmpty().ifBlank { "未填写" }, color = Ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}
