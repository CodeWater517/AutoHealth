package dev.autohealth.app

import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.time.LocalDate

@Composable
internal fun QuickAddButton() {
    var menu by remember { mutableStateOf(false) }
    var kind by rememberSaveable { mutableStateOf<Kind?>(null) }
    val photo = rememberPhotoInput()
    Box {
        IconButton(onClick = { menu = true }, enabled = !photo.loading) {
            Surface(shape = CircleShape, color = Accent) {
                if (photo.loading) CircularProgressIndicator(Modifier.size(36.dp).padding(8.dp), color = Color.White)
                else Icon(Icons.Default.Add, "快速记录", Modifier.size(36.dp).padding(6.dp), tint = Color.White)
            }
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false },
            shape = RoundedCornerShape(20.dp), containerColor = Color.White) {
            listOf(Kind.Food to CardSymbol.Food, Kind.Training to CardSymbol.Training,
                Kind.Health to CardSymbol.Pulse).forEach { (item, icon) ->
                DropdownMenuItem(text = { Text("记录${item.label}") },
                    leadingIcon = { Icon(painterResource(icon.drawable), null, tint = Color.Unspecified) },
                    onClick = { menu = false; kind = item })
            }
            HorizontalDivider(color = Rule)
            DropdownMenuItem(text = { Text("拍照记录") },
                leadingIcon = { Icon(painterResource(R.drawable.intake_camera), null, tint = Ink) },
                onClick = { menu = false; photo.camera() })
            DropdownMenuItem(text = { Text("从相册选择") },
                leadingIcon = { Icon(painterResource(R.drawable.intake_album), null, tint = Ink) },
                onClick = { menu = false; photo.album() })
        }
    }
    kind?.let { IntakeEditor(it, onDismiss = { kind = null }, onSaved = { kind = null }) }
    if (photo.notice.isNotBlank()) {
        AlertDialog(onDismissRequest = photo.clear, text = { Text(photo.notice) },
            confirmButton = { TextButton(onClick = photo.clear) { Text("知道了") } })
    } else photo.image?.let { image ->
        PhotoReview(image, "", Kind.Food, allowNetwork = true, onDismiss = photo.clear, onSaved = photo.clear)
    }
}

@Composable
internal fun ReferenceImage(image: IntakePhoto) {
    var large by remember { mutableStateOf(false) }
    Image(image.preview.asImageBitmap(), "核对原图", Modifier.fillMaxWidth()
        .height(if (large) 360.dp else 136.dp).clip(RoundedCornerShape(12.dp)).clickable { large = !large })
}

// A model draft has initial values but is never an existing row. Only explicitly
// selected history items may carry an existing ID and version into this editor.
@Composable
internal fun IntakeEditor(
    kind: Kind, initial: Entry? = null, original: Entry? = null, version: Long = 0L,
    photo: IntakePhoto? = null, caption: String = "",
    onDismiss: () -> Unit, onSaved: () -> Unit
) {
    val vm = LocalHealth.current
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var showOld by rememberSaveable { mutableStateOf(false) }
    EditorSheet(onDismiss) {
        if (photo != null) {
            ReferenceImage(photo)
        }
        if (caption.isNotBlank()) Text(caption, color = Muted)
        if (original != null) {
            Panel {
                SectionTitle("修改已有记录")
                Text("${original.date} · ${original.name} · ${original.valueLabel}")
                if (caption.isNotBlank() && initial == original)
                    Text("在下方修改记录或添加备注", color = Muted, fontSize = 14.sp)
                TextButton(onClick = { showOld = !showOld }) { Text(if (showOld) "收起原记录" else "查看原记录") }
                if (showOld) EntryDetail(original)
            }
        }
        RecordEditor(kind, initial, initial?.date ?: LocalDate.now(), state.entries, onDismiss, null) { entry ->
            if (original != null && (original.id != entry.id || state.entries.none { it == original })) {
                vm.message.value = "原记录已变化，请重新选择并核对。"
            } else if (entry == original) {
                vm.message.value = "记录未修改"
            } else {
                vm.persistEntry(entry, version, original) {
                    Toast.makeText(context, if (original == null) "已保存到${kind.label}历史" else "已更新${kind.label}记录",
                        Toast.LENGTH_SHORT).show()
                    onSaved()
                }
            }
        }
    }
}

@Composable
internal fun PhotoReview(
    image: IntakePhoto, text: String, defaultKind: Kind?, allowNetwork: Boolean,
    onDismiss: () -> Unit, onSaved: () -> Unit
) {
    val vm = LocalHealth.current
    val scope = rememberCoroutineScope()
    var online by remember { mutableStateOf<Boolean?>(if (allowNetwork) null else false) }
    var caption by rememberSaveable { mutableStateOf(text) }
    var kind by rememberSaveable { mutableStateOf(defaultKind ?: if (!allowNetwork) Kind.Food else null) }
    var editing by rememberSaveable { mutableStateOf<Kind?>(null) }
    var itemize by remember { mutableStateOf(false) }
    var plate by rememberSaveable { mutableStateOf("") }
    var suggested by rememberSaveable { mutableStateOf("") }
    var pending by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("") }
    LaunchedEffect(allowNetwork) {
        if (allowNetwork) {
            online = try {
                val status = vm.request("ai/status")
                itemize = status.optBoolean("photo_items")
                status.optBoolean("photo")
            }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { false }
        }
        if (online == false && kind == null) kind = Kind.Food
    }
    fun suggest(entry: Entry) {
        suggested = JSONObject().put("id", entry.id).put("data", entry.toData()).toString()
    }
    if (plate.isNotEmpty() && editing == null) {
        PhotoMealReview(image, caption, plate, onChange = { plate = it }, onClose = { plate = "" }) { fill ->
            val saved = JSONObject(suggested)
            val entry = readEntry(saved.getString("id"), Kind.Food.wireName, saved.getJSONObject("data"))
            suggest(entry.copy(name = fill.name, amount = fill.kcal, protein = fill.protein,
                carbs = fill.carbs, fat = fill.fat, source = fill.source, foodDetail = fill.foodDetail))
            editing = Kind.Food
        }
        return
    }
    editing?.let { type ->
        val entry = remember(suggested) {
            if (suggested.isBlank()) null else JSONObject(suggested).let {
                readEntry(it.getString("id"), type.wireName, it.getJSONObject("data"))
            }
        }
        IntakeEditor(type, initial = entry, photo = image, caption = caption,
            onDismiss = { editing = null }, onSaved = onSaved)
        return
    }
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text("照片记录") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                ReferenceImage(image)
                OutlinedTextField(caption, { caption = it.take(3000) }, enabled = !pending,
                    placeholder = { Text(when (kind) {
                        Kind.Food -> "例如：午餐，米饭只吃了半碗"
                        Kind.Training -> "例如：只记录截图里的跑步"
                        Kind.Health -> "例如：只记体重，昨天早上测的"
                        null -> "可以补充份量、日期或要记录的项目"
                    }) },
                    label = { Text("补充说明（可选）") }, maxLines = 3, modifier = Modifier.fillMaxWidth())
                if (!pending) OptionField("记录类型", kind?.label ?: "自动识别",
                    listOfNotNull("自动识别".takeUnless { online == false }, "饮食", "训练", "健康")) { label ->
                    kind = Kind.entries.find { it.label == label }
                    notice = ""
                }
                if (online == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (online == true && !pending)
                    Text("识别时，服务器会把这张照片和说明发给视觉模型供应商。", color = Muted)
                if (notice.isNotEmpty()) Text(notice, color = MaterialTheme.colorScheme.error)
                if (pending) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text("照片已发送", color = Muted, fontSize = 14.sp)
                }
                if (online == true) {
                    Button(modifier = Modifier.fillMaxWidth(), enabled = !pending, onClick = {
                        if (pending) return@Button
                        pending = true
                        notice = ""
                        scope.launch {
                            try {
                                val result = analyzePhoto(vm, image, caption, kind,
                                    itemize && (kind == null || kind == Kind.Food))
                                suggest(result.entry)
                                if (result.foods.isNotEmpty()) plate = result.foods.saveRows()
                                else editing = result.entry.kind
                            } catch (e: CancellationException) { throw e }
                            catch (e: Exception) {
                                notice = when ((e as? ApiError)?.code) {
                                    422 -> "请换一张只含一条记录的照片，或对照填写。"
                                    404, 503 -> "识别服务不可用，请对照填写。"
                                    else -> "图片识别失败，请重试或对照填写。"
                                }
                            } finally { pending = false }
                        }
                    }) { Text(if (pending) "识别中…" else "同意并识别") }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = !pending, onClick = {
                suggested = ""
                if (kind == null) notice = "请选择记录类型" else editing = kind
            }) { Text("对照填写") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(if (pending) "停止等待" else "取消") } })
}
