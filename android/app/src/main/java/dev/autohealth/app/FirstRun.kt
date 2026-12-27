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
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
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
    "增肌" to "关注力量训练和每组负重",
    "维持体重" to "跟踪体重变化与饮食记录",
    "体能提升" to "回顾有氧时长和距离"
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
    val heightError = height.isNotEmpty() && cm == null
    val weightError = weight.isNotEmpty() && kg == null
    BackHandler(enabled = goalStep && !busy) { goalStep = false }
    WelcomePage {
        if (state.trial) TrialBar()
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            repeat(2) { index ->
                Box(Modifier.padding(end = 5.dp).size(30.dp, 5.dp)
                    .background(if (index == 0 || goalStep) Accent else Rule, CircleShape))
            }
            Spacer(Modifier.weight(1f))
            TextButton(enabled = !busy, onClick = {
                if (goalStep) goalStep = false else vm.finishSetup()
            }) { Text(if (goalStep) "上一步" else "跳过设置") }
        }
        AnimatedContent(goalStep, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "初始档案") { choose ->
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                if (!choose) {
                    Heading("建立身体档案")
                    Text("都可以留空，之后在「我的」里补充。", color = Muted)
                    WelcomeField("昵称", name, enabled = !busy) { name = it.take(40) }
                    WelcomeField("身高", height, KeyboardType.Decimal, unit = "cm", enabled = !busy,
                        error = if (heightError) "身高需大于 0 且不超过 400，最多一位小数" else "") { height = it }
                    WelcomeField("今天的体重", weight, KeyboardType.Decimal, unit = "kg", enabled = !busy,
                        error = if (weightError) "体重需大于 0 且小于 1000，最多一位小数" else "",
                        done = { focus.clearFocus() }) { weight = it }
                    Text("填写体重后，完成设置时会保存为今天的测量记录。", color = Muted, fontSize = 14.sp)
                } else {
                    Heading("想先关注什么？")
                    Text("选一个当前目标，之后可以随时调整。", color = Muted)
                    Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        setupGoals.forEach { (option, description) ->
                            val selected = option == goal
                            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
                                .background(if (selected) Selected else Color.White)
                                .selectable(selected, enabled = !busy, role = Role.RadioButton) { goal = if (selected) "" else option }
                                .padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    SectionTitle(option)
                                    Text(description, color = Muted, fontSize = 14.sp)
                                }
                                RadioButton(selected, onClick = null)
                            }
                        }
                    }
                }
            }
        }
        Button(enabled = !busy && !heightError && !weightError,
            modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp), onClick = {
                focus.clearFocus()
                if (!goalStep) goalStep = true else vm.finishSetup(name, cm?.let(::fmt).orEmpty(), kg, goal)
            }) {
            Text(when {
                busy -> "正在保存…"
                !goalStep -> "下一步"
                goal.isEmpty() -> "暂不选目标，进入首页"
                else -> "完成设置"
            }, fontSize = 16.sp)
        }
    }
}
