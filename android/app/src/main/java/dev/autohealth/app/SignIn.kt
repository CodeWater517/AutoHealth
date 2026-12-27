package dev.autohealth.app

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
private fun AccountLine(
    hint: String, value: String, type: KeyboardType, busy: Boolean,
    onChange: (String) -> Unit, error: String = "", done: (() -> Unit)? = null,
    help: (() -> Unit)? = null
) {
    val focus = LocalFocusManager.current
    val secret = type == KeyboardType.Password
    var reveal by remember(hint) { mutableStateOf(false) }
    var focused by remember { mutableStateOf(false) }
    val accent by animateColorAsState(
        when {
            error.isNotEmpty() -> MaterialTheme.colorScheme.error
            focused -> Accent
            else -> Rule
        }, label = "输入行"
    )
    val style = MaterialTheme.typography.bodyLarge.copy(color = Ink, fontSize = 17.sp)
    fun advance() {
        if (done != null) done() else focus.moveFocus(FocusDirection.Next)
    }
    BasicTextField(
        value, onValueChange = onChange, enabled = !busy, singleLine = true,
        modifier = Modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused }
            .semantics { contentDescription = hint }
            .onPreviewKeyEvent {
                if (it.key != Key.Enter && it.key != Key.NumPadEnter) false
                else {
                    if (it.type == KeyEventType.KeyUp) advance()
                    true
                }
            },
        textStyle = style, cursorBrush = SolidColor(Accent),
        visualTransformation = if (secret && !reveal) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = type, autoCorrectEnabled = false,
            imeAction = if (done == null) ImeAction.Next else ImeAction.Done),
        keyboardActions = KeyboardActions(onNext = { advance() }, onDone = { advance() }),
        decorationBox = { field ->
            Row(Modifier.fillMaxWidth().heightIn(min = 66.dp), verticalAlignment = Alignment.CenterVertically) {
                if (type == KeyboardType.Phone) {
                    Text("+86", style = style, fontWeight = FontWeight.Medium)
                    VerticalDivider(Modifier.padding(horizontal = 16.dp).height(18.dp), color = Rule)
                }
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (value.isEmpty()) Text(hint, style = style, color = Muted.copy(alpha = .82f))
                    field()
                }
                if (secret || help != null || (type == KeyboardType.Phone && focused && value.isNotEmpty())) {
                    IconButton(enabled = !busy, modifier = Modifier.focusProperties { canFocus = false },
                        onClick = {
                            when {
                                secret -> reveal = !reveal
                                help != null -> help()
                                else -> onChange("")
                            }
                        }) {
                        val (drawable, action) = when {
                            help != null -> R.drawable.account_help to "如何获取邀请码"
                            !secret -> R.drawable.account_clear to "清空手机号"
                            reveal -> R.drawable.account_eye to "隐藏密码"
                            else -> R.drawable.account_hidden to "显示密码"
                        }
                        Icon(painterResource(drawable), action, tint = Muted, modifier = Modifier.size(22.dp))
                    }
                }
            }
        }
    )
    HorizontalDivider(color = accent)
    if (error.isNotEmpty()) Text(error, Modifier.padding(top = 6.dp), color = MaterialTheme.colorScheme.error,
        style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun ServerDialog(initial: String, cancel: () -> Unit, save: (String) -> Unit) {
    var address by rememberSaveable { mutableStateOf(initial) }
    var invalid by remember { mutableStateOf(false) }
    fun confirm() {
        val origin = runCatching { normalizeOrigin(address) }.getOrNull()
        if (origin == null) invalid = true else save(origin)
    }
    AlertDialog(onDismissRequest = cancel, title = { Text("服务器设置") },
        text = {
            Column {
                Text("仅使用你信任的 HTTPS 站点。", color = Muted)
                AccountLine("https://", address, KeyboardType.Uri, false, { address = it.trim(); invalid = false },
                    error = if (invalid) "请填写 HTTPS 根地址，不含路径" else "", done = ::confirm)
            }
        },
        confirmButton = { TextButton(onClick = ::confirm) { Text("保存") } },
        dismissButton = { TextButton(onClick = cancel) { Text("取消") } })
}

private enum class InvalidField { User, Password, Code }

@Composable
internal fun LoginScreen(state: HealthState) {
    val vm = LocalHealth.current
    val message by vm.message.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val focus = LocalFocusManager.current
    val context = LocalContext.current
    val bound = state.origin.isNotEmpty()
    var server by rememberSaveable { mutableStateOf(state.origin.ifBlank { BuildConfig.DEFAULT_ORIGIN }) }
    var legacy by rememberSaveable { mutableStateOf(bound && !isMobile(state.username)) }
    var register by rememberSaveable { mutableStateOf(false) }
    var user by rememberSaveable { mutableStateOf(state.username) }
    var password by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var invalid by remember { mutableStateOf<InvalidField?>(null) }
    var more by remember { mutableStateOf(false) }
    var help by rememberSaveable { mutableStateOf(false) }
    var configure by rememberSaveable { mutableStateOf(false) }
    val secondary = !bound && (register || legacy)
    val userError = when {
        !legacy && !isMobile(user) -> "请输入 11 位中国大陆手机号"
        user.isBlank() -> "请输入用户名"
        else -> ""
    }
    val passwordError = when {
        register && (password.trim().let { it.codePointCount(0, it.length) } < 12 ||
            password.codePointCount(0, password.length) > 128) -> "密码需包含 12 至 128 个字符"
        password.isEmpty() -> "请输入密码"
        else -> ""
    }
    val codeError = if (register && !code.matches(Regex("[a-f0-9]{16}"))) "请输入 16 位邀请码" else ""
    fun switchMode(signUp: Boolean = false, username: Boolean = false) {
        focus.clearFocus()
        if (username != legacy) user = ""
        register = signUp
        legacy = username
        password = ""
        code = ""
        invalid = null
        vm.message.value = ""
    }
    fun submit() {
        if (busy) return
        invalid = when {
            userError.isNotEmpty() -> InvalidField.User
            passwordError.isNotEmpty() -> InvalidField.Password
            codeError.isNotEmpty() -> InvalidField.Code
            else -> null
        }
        if (invalid != null) return
        focus.clearFocus()
        if (server.isBlank()) configure = true
        else vm.login(server, user, password, code.takeIf { register })
    }
    BackHandler(enabled = secondary) { if (!busy) switchMode() }
    if (help) AlertDialog(onDismissRequest = { help = false },
        title = { Text("如何获取邀请码？") },
        text = { Text("请联系管理员，在「我的 → 设置 → 生成邀请码」获取。邀请码限用一次，24 小时内有效。") },
        confirmButton = { TextButton(onClick = { help = false }) { Text("知道了") } })
    if (configure) ServerDialog(server, { configure = false }) {
        if (it != server) {
            password = ""
            code = ""
            invalid = null
            vm.message.value = ""
        }
        server = it
        configure = false
    }
    Box(Modifier.fillMaxSize().background(Color.White).safeDrawingPadding().imePadding(),
        contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 488.dp).fillMaxSize().verticalScroll(rememberScrollState())) {
            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 12.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically) {
                if (secondary) IconButton(onClick = { switchMode() }, enabled = !busy) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回登录", tint = Ink)
                }
                Spacer(Modifier.weight(1f))
                if (!bound) Box {
                    IconButton(onClick = { more = true }, enabled = !busy) {
                        Icon(Icons.Default.MoreVert, "更多", tint = Ink)
                    }
                    DropdownMenu(expanded = more, onDismissRequest = { more = false }) {
                        if (!bound && !legacy) DropdownMenuItem(text = { Text("原账号登录") }, onClick = {
                            more = false
                            switchMode(username = true)
                        })
                        if (secondary) DropdownMenuItem(text = { Text("使用测试账号体验") }, onClick = {
                            more = false
                            context.startActivity(Intent(context, TrialActivity::class.java))
                        })
                        if (!bound) DropdownMenuItem(text = { Text("服务器设置") }, onClick = {
                            more = false
                            configure = true
                        })
                    }
                }
            }
            Column(Modifier.fillMaxWidth().padding(horizontal = 32.dp)) {
                Spacer(Modifier.height(50.dp))
                Text(when {
                    register -> "注册 AutoHealth"
                    legacy && !bound -> "原账号登录"
                    else -> "登录 AutoHealth"
                }, fontSize = 28.sp, lineHeight = 36.sp, fontWeight = FontWeight.SemiBold, color = Ink)
                Spacer(Modifier.height(32.dp))
                if (bound) {
                    Text(maskedAccount(user), color = Ink, fontSize = 18.sp)
                    Text("本机已绑定此账号", Modifier.padding(top = 6.dp), color = Muted)
                } else {
                    AccountLine(if (legacy) "用户名" else "手机号", user,
                        if (legacy) KeyboardType.Text else KeyboardType.Phone, busy, {
                            user = if (legacy) it.take(128) else localPhone(it).take(30)
                            vm.message.value = ""
                        }, error = if (invalid == InvalidField.User) userError else "")
                }
                AccountLine(if (register) "设置密码（12–128 位）" else "密码", password,
                    KeyboardType.Password, busy, { password = it; vm.message.value = "" },
                    error = if (invalid == InvalidField.Password) passwordError else "",
                    done = if (register) null else ::submit)
                if (register) {
                    AccountLine("邀请码", code, KeyboardType.Ascii, busy, {
                        code = it.trim().lowercase()
                        vm.message.value = ""
                    }, error = if (invalid == InvalidField.Code) codeError else "",
                        done = ::submit, help = { help = true })
                }
                if (!bound && (server.isBlank() || server != BuildConfig.DEFAULT_ORIGIN)) {
                    TextButton(onClick = { configure = true }, enabled = !busy) {
                        Text(server.ifBlank { "设置服务器地址" })
                    }
                }
                if (message.isNotBlank()) Text(message, Modifier.padding(top = 12.dp),
                    color = MaterialTheme.colorScheme.error)
                Spacer(Modifier.height(32.dp))
                Button(onClick = ::submit, enabled = !busy, shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
                    Text(when {
                        busy -> if (register) "正在注册…" else "正在登录…"
                        register -> "注册并登录"
                        else -> "登录"
                    }, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                }
                if (!register && !bound) {
                    TextButton(onClick = { switchMode(signUp = !legacy) }, enabled = !busy,
                        modifier = Modifier.align(Alignment.CenterHorizontally).padding(top = 10.dp)) {
                        Text(if (legacy) "手机号登录" else "注册新账号", fontSize = 15.sp)
                    }
                }
            }
            if (!secondary) {
                Spacer(Modifier.weight(1f))
                Box(Modifier.padding(vertical = 24.dp)) { TrialButton(!busy) }
            }
        }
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
