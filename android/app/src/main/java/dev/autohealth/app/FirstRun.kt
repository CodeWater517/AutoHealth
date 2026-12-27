package dev.autohealth.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.room.Room

// A separate activity owns the trial ViewModel across rotations. Finishing
// the activity closes its in-memory database and leaves the signed-in app intact.
class TrialActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val vm = viewModel<HealthViewModel> {
                HealthViewModel(application, Room.inMemoryDatabaseBuilder(application, HealthDatabase::class.java).build())
            }
            MaterialTheme(colorScheme = healthColors) { App(vm) }
        }
    }
}

@Composable
internal fun TrialBar() {
    val activity = LocalContext.current as TrialActivity
    Row(Modifier.fillMaxWidth().background(Selected, RoundedCornerShape(14.dp)).padding(start = 14.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text("测试账号 · 退出即清空", Modifier.weight(1f), color = Active, fontSize = 14.sp)
        TextButton(onClick = { activity.finish() }) { Text("退出体验") }
    }
}

internal val setupGoals = linkedMapOf(
    "增肌" to R.drawable.goal_strength,
    "维持体重" to R.drawable.goal_balance,
    "体能提升" to R.drawable.goal_cardio
)

internal fun setupMeasurement(value: String, max: Double): Double? =
    value.replace(',', '.').takeIf { it.matches(Regex("[0-9]{1,3}(\\.[0-9]?)?")) }
        ?.toDoubleOrNull()?.takeIf { it > 0 && it <= max }

@Composable
internal fun SetupScreen(state: HealthState) {
    val vm = LocalHealth.current
    val busy by vm.busy.collectAsStateWithLifecycle()
    val focus = LocalFocusManager.current
    var goalStep by rememberSaveable { mutableStateOf(false) }
    var name by rememberSaveable { mutableStateOf("") }
    var height by rememberSaveable { mutableStateOf("") }
    var weight by rememberSaveable { mutableStateOf("") }
    var goal by rememberSaveable { mutableStateOf("") }
    val cm = setupMeasurement(height, 400.0)
    val kg = setupMeasurement(weight, 999.9)
    val valid = (height.isEmpty() || cm != null) && (weight.isEmpty() || kg != null)

    fun back() {
        focus.clearFocus()
        goalStep = false
    }
    fun finish(selected: String) = vm.finishSetup(name, cm?.let(::fmt).orEmpty(), kg, selected)
    BackHandler(enabled = goalStep || busy) { if (!busy) back() }
    Box(Modifier.fillMaxSize().background(Color.White).safeDrawingPadding().imePadding(),
        contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 488.dp).fillMaxSize()) {
            Box(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 12.dp)) {
                if (goalStep) IconButton(onClick = ::back, enabled = !busy, modifier = Modifier.align(Alignment.CenterStart)) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "上一步", tint = Ink)
                }
                Row(Modifier.align(Alignment.Center).semantics {
                    contentDescription = if (goalStep) "第二步，共两步" else "第一步，共两步"
                }, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    HorizontalDivider(Modifier.width(32.dp), 3.dp, Accent)
                    HorizontalDivider(Modifier.width(32.dp), 3.dp, if (goalStep) Accent else Rule)
                }
                TextButton(enabled = !busy, modifier = Modifier.align(Alignment.CenterEnd), onClick = {
                    focus.clearFocus()
                    if (goalStep) finish("") else vm.finishSetup()
                }) { Text("跳过", color = Muted, fontSize = 15.sp) }
            }
            AnimatedContent(goalStep, modifier = Modifier.weight(1f).fillMaxWidth(),
                transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "建档步骤") { choose ->
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                    .padding(horizontal = 32.dp).padding(top = 50.dp, bottom = 20.dp)) {
                    Text(if (choose) "你的目标是什么？" else "个人资料", color = Ink,
                        fontWeight = FontWeight.SemiBold, fontSize = 28.sp, lineHeight = 36.sp)
                    Spacer(Modifier.height(32.dp))
                    if (choose) {
                        GoalChoices(goal, !busy) { goal = if (goal == it) "" else it }
                    } else {
                        Nickname(name, !busy) { name = it.take(40) }
                        Spacer(Modifier.height(28.dp))
                        MeasurementInput("身高", "cm", height, 170, 400.0, !busy) { height = it }
                        Spacer(Modifier.height(28.dp))
                        MeasurementInput("今日体重", "kg", weight, 65, 999.9, !busy) { weight = it }
                    }
                }
            }
            Column(Modifier.padding(horizontal = 32.dp).padding(top = 8.dp, bottom = 32.dp)) {
                Button(enabled = !busy && valid, shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp), onClick = {
                        focus.clearFocus()
                        if (goalStep) finish(goal) else goalStep = true
                    }) {
                    Text(when {
                        busy -> "正在保存…"
                        !goalStep -> "下一步"
                        else -> "完成"
                    }, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                }
                if (state.trial) {
                    val activity = LocalContext.current as TrialActivity
                    TextButton(onClick = { activity.finish() }, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                        Text("退出测试体验", color = Muted)
                    }
                }
            }
        }
    }
}

@Composable
private fun Nickname(name: String, enabled: Boolean, update: (String) -> Unit) {
    BasicTextField(name, update, Modifier.fillMaxWidth().semantics { contentDescription = "昵称" },
        singleLine = true, enabled = enabled, cursorBrush = SolidColor(Accent),
        textStyle = MaterialTheme.typography.bodyLarge.copy(textAlign = TextAlign.End, color = Ink),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
        decorationBox = { field ->
            Row(Modifier.fillMaxWidth().heightIn(min = 66.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("昵称", color = Ink, fontSize = 17.sp)
                Box(Modifier.weight(1f).padding(start = 16.dp), contentAlignment = Alignment.CenterEnd) {
                    if (name.isEmpty()) Text("选填", color = Muted)
                    field()
                }
            }
        })
    HorizontalDivider(color = Rule)
}

@Composable
private fun GoalChoices(goal: String, enabled: Boolean, choose: (String) -> Unit) {
    Column(Modifier.selectableGroup()) {
        setupGoals.forEach { (option, symbol) ->
            val selected = goal == option
            val color = if (selected) Accent else Ink
            Row(Modifier.fillMaxWidth().heightIn(min = 86.dp)
                .selectable(selected, enabled = enabled, role = Role.RadioButton) { choose(option) }
                .padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                Icon(painterResource(symbol), null, Modifier.size(30.dp), tint = color)
                Text(option, Modifier.weight(1f), fontSize = 18.sp, color = color,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
                if (selected) Icon(Icons.Default.Check, null, tint = Accent)
            }
            HorizontalDivider(color = Rule)
        }
    }
}
