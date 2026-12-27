package dev.autohealth.app

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject

internal fun isMobile(value: String) = value.matches(Regex("1[3-9][0-9]{9}"))

internal fun maskedAccount(value: String) =
    if (isMobile(value)) value.take(3) + "••••" + value.takeLast(4) else value

internal fun localPhone(value: String): String {
    val compact = value.filterNot { it.isWhitespace() || it == '-' }
    return compact.removePrefix("+86")
}

@Composable
internal fun WelcomePage(content: @Composable ColumnScope.() -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize().then(appBackground).safeDrawingPadding().imePadding(),
        contentAlignment = Alignment.TopCenter) {
        val top = ((maxHeight - 620.dp) / 2).coerceIn(18.dp, 118.dp)
        Column(Modifier.widthIn(max = 480.dp).fillMaxSize().verticalScroll(rememberScrollState())
            .padding(start = 24.dp, end = 24.dp, top = top, bottom = 18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            content = content)
    }
}

@Composable
internal fun WelcomeField(
    label: String, text: String, type: KeyboardType = KeyboardType.Text,
    hint: String = "", unit: String = "", error: String = "", enabled: Boolean = true,
    done: (() -> Unit)? = null, onChange: (String) -> Unit
) {
    val secret = type == KeyboardType.Password
    var visible by remember(label) { mutableStateOf(false) }
    // Consume both events so a focus change on Enter cannot click another control.
    OutlinedTextField(text, onChange, Modifier.fillMaxWidth().onPreviewKeyEvent { event ->
        if (done != null && (event.key == Key.Enter || event.key == Key.NumPadEnter)) {
            if (event.type == KeyEventType.KeyUp) done()
            true
        } else false
    }, enabled = enabled, singleLine = true,
        label = { Text(label) }, placeholder = if (hint.isBlank()) null else ({ Text(hint) }),
        prefix = if (type == KeyboardType.Phone) ({ Text("+86  ", color = Ink) }) else null,
        suffix = if (unit.isBlank()) null else ({ Text(unit) }),
        trailingIcon = if (!secret) null else ({
            TextButton(onClick = { visible = !visible }) { Text(if (visible) "隐藏" else "显示") }
        }),
        visualTransformation = if (secret && !visible) PasswordVisualTransformation() else VisualTransformation.None,
        shape = RoundedCornerShape(16.dp),
        keyboardOptions = KeyboardOptions(keyboardType = type, imeAction = if (done == null) ImeAction.Next else ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { done?.invoke() }),
        colors = OutlinedTextFieldDefaults.colors(unfocusedContainerColor = Color.White,
            focusedContainerColor = Color.White, errorContainerColor = Color.White, unfocusedBorderColor = Rule),
        isError = error.isNotEmpty(), supportingText = if (error.isEmpty()) null else ({ Text(error) }))
}

@Composable
internal fun LoginScreen(state: HealthState) {
    val vm = LocalHealth.current
    val message by vm.message.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val focus = LocalFocusManager.current
    val bound = state.origin.isNotEmpty()
    var server by rememberSaveable { mutableStateOf(state.origin.ifBlank { BuildConfig.DEFAULT_ORIGIN }) }
    var advanced by rememberSaveable { mutableStateOf(server.isBlank()) }
    var legacy by rememberSaveable { mutableStateOf(bound && !isMobile(state.username)) }
    var register by rememberSaveable { mutableStateOf(false) }
    var user by rememberSaveable { mutableStateOf(state.username) }
    var password by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var tried by remember { mutableStateOf(false) }
    val phoneError = !legacy && !isMobile(user)
    val passwordError = register && (password.trim().let { it.codePointCount(0, it.length) } < 12 ||
        password.codePointCount(0, password.length) > 128)
    val codeError = register && !code.matches(Regex("[a-f0-9]{16}"))
    fun reset() {
        focus.clearFocus()
        password = ""
        code = ""
        tried = false
        vm.message.value = ""
    }
    fun submit() {
        if (busy) return
        tried = true
        if (phoneError || passwordError || codeError || user.isBlank() || password.isEmpty() || server.isBlank()) return
        focus.clearFocus()
        vm.login(server, user, password, code.takeIf { register })
    }
    BackHandler(enabled = !bound && (register || legacy) && !busy) {
        reset()
        if (legacy) user = ""
        register = false
        legacy = false
    }
    WelcomePage {
        Row(Modifier.fillMaxWidth().padding(bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Image(painterResource(R.drawable.ic_health), null, Modifier.size(62.dp).background(Color.White, CircleShape))
            Heading("AutoHealth")
        }
        if (!bound && !legacy) {
            Row(Modifier.fillMaxWidth().selectableGroup().background(Rule, CircleShape).padding(4.dp)) {
                listOf("登录", "注册").forEachIndexed { index, title ->
                    val selected = register == (index == 1)
                    Box(Modifier.weight(1f).heightIn(min = 48.dp).clip(CircleShape)
                        .background(if (selected) Color.White else Color.Transparent)
                        .selectable(selected, enabled = !busy, role = Role.Tab) {
                            if (!selected) { reset(); register = index == 1 }
                        }, contentAlignment = Alignment.Center) {
                        Text(title, fontWeight = FontWeight.SemiBold, color = if (selected) Active else Muted)
                    }
                }
            }
        } else if (bound) {
            SectionTitle(maskedAccount(user))
            Text("本机记录已绑定此账号，登录后继续同步。", color = Muted)
        } else SectionTitle("原账号登录")
        if (!bound) {
            WelcomeField(if (legacy) "用户名" else "手机号", user,
                if (legacy) KeyboardType.Text else KeyboardType.Phone,
                if (legacy) "" else "中国大陆手机号", enabled = !busy,
                error = if (tried && phoneError) "请输入 11 位中国大陆手机号" else "") {
                user = if (legacy) it.take(128) else localPhone(it).take(30)
                vm.message.value = ""
            }
        }
        WelcomeField(if (register) "设置密码" else "密码", password, KeyboardType.Password,
            hint = if (register) "12 至 128 个字符" else "", enabled = !busy,
            error = if (tried && passwordError) "请设置 12 至 128 个字符的密码" else "",
            done = if (register || advanced) null else ::submit) {
            password = it
            vm.message.value = ""
        }
        if (register) {
            WelcomeField("邀请码", code, KeyboardType.Ascii, "由私人服务管理员提供", enabled = !busy,
                error = if (tried && codeError) "请填写 16 位邀请码" else "", done = if (advanced) null else ::submit) {
                code = it.trim().lowercase()
                vm.message.value = ""
            }
            Text("手机号仅作登录名，不发送短信。注册后本机绑定该账号，健康记录会同步到私人服务器。", color = Muted, fontSize = 14.sp)
        }
        if (advanced && !bound) {
            WelcomeField("服务器地址", server, KeyboardType.Uri, "https://", enabled = !busy, done = ::submit) {
                server = it.trim()
                vm.message.value = ""
            }
        }
        if (message.isNotEmpty()) Text(message, color = MaterialTheme.colorScheme.error)
        Button(onClick = ::submit, enabled = !busy && user.isNotBlank() && password.isNotEmpty() &&
            server.isNotBlank() && (!register || code.isNotBlank()), modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp)) {
            Text(when {
                busy -> if (register) "正在注册…" else "正在登录…"
                register -> "注册并登录"
                else -> "登录"
            }, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        }
        if (!bound) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                if (!register) TextButton(enabled = !busy, onClick = {
                    reset()
                    user = ""
                    legacy = !legacy
                }) { Text(if (legacy) "手机号登录" else "原账号登录") }
                TextButton(enabled = !busy, onClick = { advanced = !advanced }) {
                    Text(if (advanced) "收起服务器地址" else "服务器设置", color = Muted)
                }
            }
        }
        HorizontalDivider(color = Rule)
        TrialButton(!busy)
    }
}

@Composable
internal fun TrialButton(enabled: Boolean = true) {
    val context = LocalContext.current
    TextButton(enabled = enabled, onClick = { context.startActivity(Intent(context, TrialActivity::class.java)) },
        modifier = Modifier.fillMaxWidth()) { Text("使用测试账号体验") }
}

@Composable
internal fun InvitationControl() {
    val vm = LocalHealth.current
    val scope = rememberCoroutineScope()
    var allowed by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf(false) }
    var invitation by remember { mutableStateOf("") }
    LaunchedEffect(vm) {
        try { allowed = vm.request("auth/account").optBoolean("can_invite") }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { /* Unavailable offline and on older deployments. */ }
    }
    if (!allowed) return
    HorizontalDivider(color = Rule)
    Text("注册邀请仅限一人，24 小时内有效。重新生成会使旧码失效。", color = Muted)
    if (invitation.isNotBlank()) SelectionContainer { SectionTitle(invitation) }
    TextButton(enabled = !pending, onClick = {
        pending = true
        invitation = ""
        scope.launch {
            try { invitation = vm.request("auth/invitation", JSONObject()).getString("invitation") }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { vm.message.value = "未能获取邀请码，请检查网络后重试" }
            finally { pending = false }
        }
    }) { Text(if (pending) "生成中…" else if (invitation.isEmpty()) "生成邀请码" else "重新生成邀请码") }
}
