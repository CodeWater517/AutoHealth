package dev.autohealth.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import org.json.JSONObject
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate

private enum class Page(val label: String, val icon: Int) {
    Home("首页", R.drawable.nav_home), Data("数据", R.drawable.nav_data),
    Coach("AI 教练", R.drawable.nav_coach), Profile("我的", R.drawable.nav_profile)
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { MaterialTheme(colorScheme = healthColors) { App() } }
    }
}

@Composable
internal fun App(vm: HealthViewModel = viewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    CompositionLocalProvider(LocalHealth provides vm) {
        when {
            !state.loaded -> Box(Modifier.fillMaxSize().then(appBackground), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            !state.loggedIn -> LoginScreen(state)
            else -> {
                if (state.onboarding) SetupScreen(state) else MainPages(state, vm)
                if (message.isNotBlank()) AlertDialog(onDismissRequest = { vm.message.value = "" },
                    text = { Text(message) },
                    confirmButton = { TextButton(onClick = { vm.message.value = "" }) { Text("知道了") } })
            }
        }
    }
}

@Composable
private fun MainPages(state: HealthState, vm: HealthViewModel) {
    val entries = state.entries
    val goal = state.goal
    val adoptedGoal = state.adoptedGoal
    var confirmingDelete by rememberSaveable { mutableStateOf(false) }
    var page by rememberSaveable { mutableStateOf(Page.Home) }
    var tab by rememberSaveable { mutableStateOf(Kind.Health) }
    var editor by rememberSaveable { mutableStateOf<Kind?>(null) }
    var editId by rememberSaveable { mutableStateOf<String?>(null) }
    var editVersion by rememberSaveable { mutableLongStateOf(0L) }
    var editSnapshot by rememberSaveable { mutableStateOf("") }
    val goalVersion = state.records.firstOrNull { it.id == GOAL_ID }?.version ?: 0L
    var editDate by rememberSaveable { mutableStateOf("") }
    var selectedDay by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedMove by rememberSaveable { mutableStateOf("") }
    var profileView by rememberSaveable { mutableStateOf(ProfileView.Main) }
    var planRequest by rememberSaveable { mutableIntStateOf(0) }
    var notice by rememberSaveable { mutableStateOf("") }
    var initialTrendDays by rememberSaveable { mutableIntStateOf(7) }
    var evidenceGoal by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingDestination by rememberSaveable { mutableStateOf<PlanDestination?>(null) }
    val screens = rememberSaveableStateHolder()
    val closeEditor = {
        editor = null
        screens.removeState("editor")
    }
    fun openDestination(destination: PlanDestination) {
        closeEditor()
        screens.removeState(Page.Data.name)
        page = Page.Data
        tab = if (destination == PlanDestination.WeightHistory) Kind.Health else Kind.Training
        initialTrendDays = if (tab == Kind.Health) 30 else 7
        evidenceGoal = when (destination) {
            PlanDestination.CardioHistory -> "体能提升"
            PlanDestination.StrengthHistory -> "增肌"
            else -> null
        }
        selectedDay = null
        notice = ""
        if (destination == PlanDestination.RecordTraining) {
            editId = null
            editDate = LocalDate.now().toString()
            editor = Kind.Training
        }
    }
    fun navigateTo(destination: PlanDestination) {
        if (editor == null) openDestination(destination) else pendingDestination = destination
    }
    val back = {
        when {
            page == Page.Data && editor != null -> closeEditor()
            page == Page.Profile && profileView != ProfileView.Main -> profileView = ProfileView.Main
            else -> page = Page.Home
        }
        notice = ""
    }
    BackHandler(enabled = page != Page.Home, onBack = back)
    pendingDestination?.let { destination ->
        AlertDialog(onDismissRequest = { pendingDestination = null },
            title = { Text("离开正在填写的记录？") },
            text = { Text("继续前往计划后，未保存的填写内容会丢失。") },
            confirmButton = { TextButton(onClick = {
                pendingDestination = null
                openDestination(destination)
            }) { Text("放弃草稿并前往") } },
            dismissButton = { TextButton(onClick = { pendingDestination = null }) { Text("保留草稿") } })
    }
    val dock by animateFloatAsState(if (page == Page.Coach) 1f else 0f, tween(210), label = "教练导航归位")
    Column(Modifier.fillMaxSize().then(appBackground)
        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top))
        .imePadding()) {
        if (state.trial) TrialBar()
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                page == Page.Coach -> screens.SaveableStateProvider("coach") {
                    CoachScreen(entries, goal, adoptedGoal, { offeredGoal ->
                        vm.saveGoal(goal, offeredGoal.takeUnless { it == adoptedGoal }, goalVersion)
                    }, planRequest, { planRequest = 0 }, { planGoal ->
                        navigateTo(when (planGoal) {
                            "维持体重" -> PlanDestination.WeightHistory
                            "体能提升" -> PlanDestination.CardioHistory
                            else -> PlanDestination.StrengthHistory
                        })
                    })
                }
                else -> screens.SaveableStateProvider(page.name) {
                    ScrollPage(if (page == Page.Data) tab.name else if (page == Page.Profile && profileView != ProfileView.EditProfile) profileView.name else "") {
                        when (page) {
                            Page.Home -> HomeScreen(entries)
                            Page.Data -> DataScreen(entries, tab, { tab = it; notice = ""; evidenceGoal = null },
                                { newKind, date ->
                                    editId = null
                                    editDate = date.toString()
                                    editor = newKind
                                    notice = ""
                                }, { entry ->
                                    editId = entry.id
                                    editVersion = state.records.first { it.id == entry.id }.version
                                    editSnapshot = entry.toData().toString()
                                    editDate = entry.date.toString()
                                    editor = entry.kind
                                    notice = ""
                                }, selectedDay?.let(LocalDate::parse),
                                { selectedDay = it.toString() }, selectedMove, { selectedMove = it }, initialTrendDays, evidenceGoal)
                            Page.Profile -> ProfileScreen(entries, goal, adoptedGoal, profileView,
                                { profileView = it }, {
                                    vm.saveGoal(it, adoptedGoal, goalVersion)
                                    profileView = ProfileView.Main
                                    notice = "目标已更新"
                                }, {
                                    planRequest++
                                    page = Page.Coach
                                    notice = ""
                                }, { planGoal ->
                                    navigateTo(if (planGoal == "维持体重") PlanDestination.WeightHistory
                                        else PlanDestination.RecordTraining)
                                })
                            Page.Coach -> Unit
                        }
                    }
                }
            }
        }
        if (page == Page.Data) editor?.let { kind ->
            EditorSheet(closeEditor) {
                val initial = remember(editId, editSnapshot) {
                    editId?.let { readEntry(it, kind.wireName, JSONObject(editSnapshot)) }
                }
                RecordEditor(kind, initial, LocalDate.parse(editDate),
                    entries, closeEditor, { confirmingDelete = true }) { entry ->
                    vm.persistEntry(entry, if (editId == null) 0L else editVersion, initial) {
                        tab = entry.kind
                        if (tab == Kind.Training) {
                            selectedDay = entry.date.toString()
                            selectedMove = entry.name
                        }
                        closeEditor()
                        notice = "已保存到${tab.label}历史"
                    }
                }
            }
        }
        if (confirmingDelete) AlertDialog(onDismissRequest = { confirmingDelete = false },
            title = { Text("删除这条记录？") },
            text = { Text("同步后，其他设备也会删除这条记录。") },
            confirmButton = { TextButton(onClick = {
                editId?.let { vm.deleteDraft(it, editVersion) }
                confirmingDelete = false
                closeEditor()
            }) { Text("删除", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { confirmingDelete = false }) { Text("取消") } })
        if (state.conflicts.isNotEmpty() && page != Page.Coach && !(page == Page.Profile && profileView == ProfileView.Settings)) {
            TextButton(onClick = { page = Page.Profile; profileView = ProfileView.Settings }) {
                Text("${state.conflicts.size} 条记录需要确认 · 前往设置")
            }
        }
        if (notice.isNotEmpty()) Text(notice, Modifier.fillMaxWidth().background(Wash)
            .padding(horizontal = 16.dp, vertical = 4.dp), fontSize = 14.sp)
        Box(Modifier.fillMaxWidth().background(Color.White.copy(alpha = dock)).navigationBarsPadding(),
            contentAlignment = Alignment.Center) {
            Surface(modifier = Modifier.widthIn(max = 540.dp).fillMaxWidth(.86f + .14f * dock)
                .padding(vertical = (6 * (1 - dock)).dp),
                shape = RoundedCornerShape((32 * (1 - dock)).dp),
                border = if (page == Page.Coach) null else BorderStroke(1.dp, Rule),
                shadowElevation = (3 * (1 - dock)).dp, color = Color.White) {
                Row(Modifier.selectableGroup().padding(4.dp)) {
                    Page.entries.forEach { item ->
                        val current = item == page
                        val tabColor = if (current) Active else Muted
                        Column(Modifier.weight(1f).heightIn(min = 48.dp).clip(CircleShape)
                            .background(if (current) Selected else Color.Transparent)
                            .selectable(current, role = Role.Tab) { page = item; notice = "" },
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center) {
                            Icon(painterResource(item.icon), null, Modifier.size(20.dp), tint = tabColor)
                            Text(item.label, fontSize = 11.sp, lineHeight = 16.sp,
                                fontWeight = FontWeight.SemiBold, color = tabColor)
                        }
                    }
                }
            }
        }
    }
}

private enum class ProfileView { Main, Goals, Settings, EditProfile }

private enum class PlanDestination { WeightHistory, StrengthHistory, CardioHistory, RecordTraining }

@Composable
private fun ScrollPage(scrollKey: String = "", content: @Composable ColumnScope.() -> Unit) {
    val scroll = key(scrollKey) { rememberScrollState() }
    Column(Modifier.fillMaxSize().verticalScroll(scroll)
        .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(11.dp), content = content)
}

@Composable fun Heading(text: String) {
    Text(text, fontSize = 28.sp, lineHeight = 35.sp, fontWeight = FontWeight.Bold, color = Ink)
}

@Composable fun SectionTitle(text: String) {
    Text(text, fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Bold, color = Ink)
}

@Composable fun Panel(tinted: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    Surface(Modifier.fillMaxWidth(), color = if (tinted) Wash else Color.White,
        shape = RoundedCornerShape(18.dp), border = if (tinted) null else BorderStroke(1.dp, Rule)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(7.dp), content = content)
    }
}

@Composable fun Primary(text: String, onClick: () -> Unit) {
    Button(onClick, Modifier.fillMaxWidth().heightIn(min = 44.dp)) {
        Text(text, fontWeight = FontWeight.SemiBold)
    }
}

@Composable fun PairLine(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(0.85f), color = Ink, fontSize = 14.sp)
        Text(value, Modifier.weight(1.15f), textAlign = TextAlign.End, color = Ink,
            fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
    }
}

@Composable
private fun ProfileScreen(entries: List<Entry>, goal: String, adoptedGoal: String?, view: ProfileView,
                          navigate: (ProfileView) -> Unit, onGoal: (String) -> Unit, discuss: () -> Unit,
                          record: (String) -> Unit) {
    val vm = LocalHealth.current
    val state by vm.state.collectAsStateWithLifecycle()
    val profile = state.profile
    if (view == ProfileView.Settings || view == ProfileView.Goals) {
        TextButton(onClick = { navigate(ProfileView.Main) }) { Text("‹ 返回我的") }
    }
    if (view == ProfileView.Settings) {
        Heading("设置")
        if (state.trial) {
            Text("测试账号仅在本机临时使用，退出后清空。同步、在线教练、设备导入和提醒不可用。", color = Muted)
            return
        }
        SyncSettings(state)
        IntegrationsPanel()
        return
    }
    if (view == ProfileView.EditProfile) {
        EditorSheet({ navigate(ProfileView.Main) }) {
            val version = rememberSaveable { state.records.firstOrNull { it.id == PROFILE_ID }?.version ?: 0L }
            BodyProfileEditor(profile) { updated ->
                vm.saveDraft(PROFILE_ID, "profile", JSONObject(updated), version)
                navigate(ProfileView.Main)
            }
        }
    }
    if (view == ProfileView.Goals) {
        Heading("选择目标")
        setupGoals.keys.forEach { option ->
            Surface(onClick = { onGoal(option) }, modifier = Modifier.fillMaxWidth(),
                color = if (goal == option) Wash else Color.White,
                border = BorderStroke(1.dp, Rule), shape = RoundedCornerShape(12.dp)) {
                Row(Modifier.padding(14.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(option)
                    if (goal == option) Text("✓")
                }
            }
        }
        return
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically) {
        Heading("我的")
        Row {
            IconButton(onClick = { navigate(ProfileView.Settings) }) {
                Icon(Icons.Default.Settings, contentDescription = "设置", tint = Ink)
            }
            QuickAddButton()
        }
    }
    val identityShape = RoundedCornerShape(18.dp)
    Box(Modifier.fillMaxWidth().clip(identityShape)
        .clickable(role = Role.Button, onClickLabel = "编辑档案") { navigate(ProfileView.EditProfile) }) {
        Box(Modifier.matchParentSize().padding(top = 15.dp)
            .background(Color.White.copy(alpha = .38f), identityShape)
            .border(1.dp, Color.White.copy(alpha = .82f), identityShape))
        Row(Modifier.fillMaxWidth().heightIn(min = 80.dp).padding(start = 14.dp, end = 14.dp, bottom = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.align(Alignment.Top).size(58.dp).background(Selected, CircleShape)
                .border(3.dp, Color.White, CircleShape), contentAlignment = Alignment.Center) {
                Icon(Icons.Default.Person, null, Modifier.size(34.dp), tint = Active)
            }
            Text(profile.getValue("name").ifBlank { "填写昵称" }, Modifier.weight(1f).padding(top = 15.dp),
                fontSize = 19.sp, fontWeight = FontWeight.Bold, color = Ink)
            Row(Modifier.padding(top = 15.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Icon(Icons.Default.Edit, null, Modifier.size(15.dp), tint = Muted)
                Text("编辑档案", color = Muted, fontSize = 14.sp)
            }
        }
    }
    Panel {
        CardTitle("身体档案", CardSymbol.Pulse)
        BodyProfileFacts(profile)
        HorizontalDivider(color = Rule)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("体重", "体脂率").forEach { metric ->
                val latest = entries.filter { it.kind == Kind.Health && it.amount != null &&
                    it.measure.ifBlank { "体重" } == metric }.minWithOrNull(healthMeasurementOrder)
                Column(Modifier.weight(1f)) {
                    Text("最近$metric", color = Muted, fontSize = 13.sp)
                    Text(latest?.valueLabel ?: "—", color = Ink, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
    Panel {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically) {
            CardTitle("目标计划", CardSymbol.Goal)
            TextButton(onClick = { navigate(ProfileView.Goals) }) { Text("修改目标") }
        }
        PairLine("当前目标", goal.ifBlank { "未设置" })
        HorizontalDivider(color = Rule)
        if (adoptedGoal == null) {
            Text("暂未采纳计划")
            Primary("和教练聊计划", discuss)
        } else {
            SectionTitle(planTitle(adoptedGoal))
            Primary(if (adoptedGoal == "维持体重") "查看体重记录" else "记录一次训练") { record(adoptedGoal) }
            TextButton(onClick = discuss) { Text("和教练聊计划") }
        }
    }
    PlansPanel()
}
