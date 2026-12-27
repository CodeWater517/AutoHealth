package dev.autohealth.app

import android.app.Activity
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.json.JSONObject

private fun Entry.asDraft(version: Long = 0) = JSONObject().put("id", id).put("kind", kind.wireName)
    .put("data", toData()).put("version", version).toString()

private fun String.restoreEntry() = JSONObject(this).let {
    readEntry(it.getString("id"), it.getString("kind"), it.getJSONObject("data"))
}

internal fun insertSpeech(value: TextFieldValue, words: String, max: Int): TextFieldValue? {
    if (words.isBlank()) return null
    val range = value.selection
    val next = value.text.replaceRange(range.min, range.max, words)
    if (next.length > max) return null
    return TextFieldValue(next, TextRange(range.min + words.length))
}

@Composable
private fun SelectHistory(onClose: () -> Unit, onPick: (String) -> Unit) {
    val state by LocalHealth.current.state.collectAsStateWithLifecycle()
    var query by rememberSaveable { mutableStateOf("") }
    var category by rememberSaveable { mutableStateOf("全部") }
    val rows = remember(state.entries, query, category) {
        state.entries.filter {
            (category == "全部" || it.kind.label == category) &&
                "${it.date} ${it.meal} ${it.name}".contains(query.trim(), ignoreCase = true)
        }
    }
    PickerSheet("补充哪条记录？", onClose) {
        OutlinedTextField(query, { query = it.take(100) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("搜索名称、餐次或日期") }, shape = RoundedCornerShape(14.dp))
        PickerTabs(listOf("全部", "饮食", "训练", "健康"), category) { category = it }
        if (rows.isEmpty()) Text("没有匹配的记录", color = Muted, modifier = Modifier.padding(vertical = 16.dp))
        LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false)) {
            items(rows, key = { it.id }) { entry ->
                Column(Modifier.fillMaxWidth().clickable {
                    state.records.firstOrNull { it.id == entry.id }?.let { onPick(entry.asDraft(it.version)) }
                }.padding(vertical = 12.dp)) {
                    Text(listOf(entry.meal, entry.name).filter { it.isNotEmpty() }.joinToString(" · "), color = Ink)
                    Text("${entry.measuredTime?.let { entry.measurementLabel } ?: entry.date} · ${entry.valueLabel}",
                        color = Muted, fontSize = 14.sp)
                }
                HorizontalDivider(color = Rule)
            }
        }
    }
}

@Composable
internal fun CoachComposer(
    value: TextFieldValue, onChange: (TextFieldValue) -> Unit, onSend: () -> Unit,
    online: Boolean, enabled: Boolean = true, mode: String = "chat", placeholder: String,
    onEngaged: () -> Unit = {}, onContextChanged: (Boolean) -> Unit = {}
) {
    val focus = LocalFocusManager.current
    val photo = rememberPhotoInput()
    var review by rememberSaveable { mutableStateOf(false) }
    var choosing by rememberSaveable { mutableStateOf(false) }
    var selection by rememberSaveable { mutableStateOf("") }
    var preview by rememberSaveable { mutableStateOf("") }
    var notice by rememberSaveable { mutableStateOf("") }
    val target = remember(selection) { selection.takeIf { it.isNotEmpty() }?.restoreEntry() }
    val hasContext = target != null || photo.loading || photo.image != null
    LaunchedEffect(hasContext) { onContextChanged(hasContext) }
    val max = if (online) 3000 else 1000
    val ready = enabled && !photo.loading
    val sendable = ready && (value.text.isNotBlank() || photo.image != null || target != null || mode == "weekly")
    fun clear() {
        photo.clear()
        onChange(TextFieldValue(""))
        preview = ""
        selection = ""
        review = false
        notice = ""
    }
    fun send() {
        if (!sendable) return
        focus.clearFocus()
        onEngaged()
        notice = ""
        val input = value.text.trim()
        when {
            target != null -> preview = supplement(target, input).asDraft()
            mode == "chat" && requestsEdit(input) -> choosing = true
            photo.image != null -> review = true
            mode == "chat" -> quickEntry(input)?.let { preview = it.asDraft() } ?: onSend()
            else -> onSend()
        }
    }
    val speech = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val words = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull().orEmpty()
            val next = insertSpeech(value, words, max)
            when {
                words.isBlank() -> notice = "未听清，请重试或打字"
                next == null -> notice = "转写后超过 $max 字，请缩短后重试"
                else -> {
                    notice = ""
                    onChange(next)
                }
            }
        }
    }

    if (choosing) SelectHistory({ choosing = false }) { encoded ->
        selection = encoded
        choosing = false
        if (value.text.isNotBlank() || photo.image != null)
            preview = supplement(encoded.restoreEntry(), value.text).asDraft()
    }
    if (preview.isNotEmpty()) {
        val draft = remember(preview) { preview.restoreEntry() }
        IntakeEditor(draft.kind, draft, target, if (target == null) 0 else JSONObject(selection).getLong("version"),
            photo = photo.image, caption = value.text.trim(),
            onDismiss = { preview = "" }, onSaved = ::clear)
    }
    if (review) photo.image?.let { image ->
        PhotoReview(image, value.text, Kind.entries.find { it.wireName == mode },
            allowNetwork = online, onDismiss = { review = false }, onSaved = ::clear)
    }

    Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp)
        .shadow(8.dp, RoundedCornerShape(30.dp))
        .background(Color.White)
        .padding(horizontal = 6.dp, vertical = 5.dp)) {
        if (notice.isNotEmpty() || photo.notice.isNotEmpty()) {
            Row(Modifier.padding(start = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(notice.ifEmpty { photo.notice }, Modifier.weight(1f), fontSize = 14.sp, color = Muted)
                IconButton(onClick = { notice = ""; photo.dismissNotice() }) {
                    Icon(Icons.Default.Close, "关闭提示")
                }
            }
        }
        if (target != null) {
            Row(Modifier.padding(start = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("补充 · ${target.date} · ${target.name}", Modifier.weight(1f).clickable { choosing = true }.padding(8.dp),
                    maxLines = 1, overflow = TextOverflow.Ellipsis, color = Accent)
                IconButton(onClick = { selection = "" }) { Icon(Icons.Default.Close, "取消补充") }
            }
        }
        photo.image?.let { image ->
            Row(Modifier.fillMaxWidth().padding(start = 9.dp, top = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Image(image.preview.asImageBitmap(), "待核对的照片",
                    Modifier.size(60.dp).clip(RoundedCornerShape(12.dp)).clickable { send() })
                Text(if (target == null) "可附说明，发送前核对" else "对照照片修改原记录",
                    Modifier.weight(1f).padding(start = 10.dp), fontSize = 14.sp, color = Muted)
                IconButton(enabled = ready, onClick = { review = false; photo.clear() }) { Icon(Icons.Default.Close, "移除照片") }
            }
        }
        if (photo.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        Row(Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically) {
            IconButton(enabled = ready, onClick = {
                focus.clearFocus()
                onEngaged()
                notice = ""
                try {
                    speech.launch(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                        .putExtra(RecognizerIntent.EXTRA_PROMPT, "说出问题或记录，转写后可以修改")
                        .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true))
                } catch (_: Exception) { notice = "语音识别不可用，请检查系统服务或直接打字" }
            }) { Icon(painterResource(R.drawable.intake_mic), "语音转文字", tint = Muted) }
            BasicTextField(value = value, onValueChange = {
                onEngaged()
                if (it.text.length <= max) { onChange(it); notice = "" } else notice = "最多输入 $max 字"
            }, enabled = enabled, modifier = Modifier.weight(1f)
                .heightIn(min = 48.dp).onPreviewKeyEvent { key ->
                    if (key.key == Key.Enter && !key.isShiftPressed && value.composition == null) {
                        if (key.type == KeyEventType.KeyUp) send()
                        true
                    } else false
                }.semantics { contentDescription = "发给 AI 教练的消息" },
                maxLines = 4, textStyle = MaterialTheme.typography.bodyLarge.copy(color = Ink),
                cursorBrush = SolidColor(Accent), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { send() }),
                decorationBox = { inner ->
                    Box(Modifier.padding(horizontal = 2.dp, vertical = 10.dp), contentAlignment = Alignment.CenterStart) {
                        if (value.text.isEmpty()) Text(when {
                            target != null -> "补充或更正…"
                            photo.image != null -> "补充说明…"
                            else -> placeholder
                        }, maxLines = 1, overflow = TextOverflow.Ellipsis, color = Muted)
                        inner()
                    }
                })
            IconButton(enabled = ready, onClick = { focus.clearFocus(); onEngaged(); photo.camera() }) {
                Icon(painterResource(R.drawable.intake_camera), "拍照", tint = Muted)
            }
            IconButton(enabled = ready, onClick = { focus.clearFocus(); onEngaged(); photo.album() }) {
                Icon(painterResource(R.drawable.intake_album), "选择照片", tint = Muted)
            }
            IconButton(enabled = sendable, onClick = ::send) {
                Box(Modifier.size(38.dp).background(if (sendable) Accent else Wash, CircleShape), contentAlignment = Alignment.Center) {
                    Icon(Icons.AutoMirrored.Filled.ArrowForward, if (target == null) "发送消息" else "核对修改",
                        Modifier.rotate(-90f), tint = if (sendable) Color.White else Muted)
                }
            }
        }
    }
}
