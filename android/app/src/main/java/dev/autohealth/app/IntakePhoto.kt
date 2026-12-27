package dev.autohealth.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import android.net.Uri
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.TimeZone
import java.util.UUID

private const val MAX_INPUT = 24 * 1024 * 1024
private const val MAX_JPEG = 1_500_000
private const val LONG_EDGE = 1600

internal data class IntakePhoto(val preview: Bitmap, val jpeg: ByteArray)

private fun InputStream.boundedBytes(): ByteArray {
    val out = ByteArrayOutputStream()
    val chunk = ByteArray(32 * 1024)
    while (true) {
        val count = read(chunk)
        if (count < 0) return out.toByteArray()
        require(count > 0 && out.size() + count <= MAX_INPUT)
        out.write(chunk, 0, count)
    }
}

// Apply camera orientation before removing all metadata, including location.
// Bound both compressed input and sampled pixels before allocating a bitmap.
internal fun preparePhoto(input: InputStream): IntakePhoto {
    val raw = input.boundedBytes()
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(raw, 0, raw.size, options)
    val edge = maxOf(options.outWidth, options.outHeight)
    require(edge in 1..24000 && minOf(options.outHeight, options.outWidth) > 0)
    options.inJustDecodeBounds = false
    while (edge / options.inSampleSize.coerceAtLeast(1) > 2048) {
        options.inSampleSize = 2 * options.inSampleSize.coerceAtLeast(1)
    }
    val orientation = runCatching {
        ExifInterface(raw.inputStream()).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)
    }.getOrDefault(1)
    val source = requireNotNull(BitmapFactory.decodeByteArray(raw, 0, raw.size, options))
    val transform = Matrix().apply {
        when (orientation) {
            2 -> setScale(-1f, 1f)
            3 -> setRotate(180f)
            4 -> setScale(1f, -1f)
            5 -> { setRotate(90f); postScale(-1f, 1f) }
            6 -> setRotate(90f)
            7 -> { setRotate(-90f); postScale(-1f, 1f) }
            8 -> setRotate(-90f)
        }
        val scale = minOf(1f, LONG_EDGE.toFloat() / maxOf(source.width, source.height))
        postScale(scale, scale)
    }
    val preview = Bitmap.createBitmap(source, 0, 0, source.width, source.height, transform, true)
    if (preview !== source) source.recycle()
    val output = ByteArrayOutputStream()
    for (quality in listOf(88, 74, 55)) {
        output.reset()
        require(preview.compress(Bitmap.CompressFormat.JPEG, quality, output))
        if (output.size() <= MAX_JPEG) return IntakePhoto(preview, output.toByteArray())
    }
    error("Photo too large")
}

internal class PhotoInput(
    val image: IntakePhoto?,
    val loading: Boolean,
    val notice: String,
    val camera: () -> Unit,
    val album: () -> Unit,
    val dismissNotice: () -> Unit,
    val clear: () -> Unit
)

@Composable
internal fun rememberPhotoInput(): PhotoInput {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var cameraFile by rememberSaveable { mutableStateOf<String?>(null) }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var image by remember { mutableStateOf<IntakePhoto?>(null) }
    var loading by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("") }
    val cameraDir = remember { File(context.cacheDir, "intake-camera") }
    val draftDir = remember { File(context.cacheDir, "intake-drafts") }

    LaunchedEffect(Unit) {
        val saved = selected
        val restored = withContext(Dispatchers.IO) {
            val expiry = System.currentTimeMillis() - 24L * 60 * 60 * 1000
            for (folder in listOf(cameraDir, draftDir)) {
                folder.listFiles()?.filter { it.lastModified() < expiry }?.forEach { it.delete() }
            }
            saved?.let {
                runCatching {
                    val bytes = File(draftDir, it).readBytes()
                    IntakePhoto(requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size)), bytes)
                }.getOrNull()
            }
        }
        if (saved != null && selected == saved) {
            image = restored
            if (restored == null) {
                selected = null
                notice = "照片缓存已失效，请重新选择"
            }
        }
    }

    fun load(uri: Uri?, camera: File? = null) {
        if (uri == null) {
            camera?.delete()
            return
        }
        loading = true
        scope.launch {
            try {
                val (next, name) = withContext(Dispatchers.IO) {
                    require(uri.scheme == "content")
                    val next = requireNotNull(context.contentResolver.openInputStream(uri)).use(::preparePhoto)
                    draftDir.mkdirs()
                    val file = File.createTempFile("draft-", ".jpg", draftDir)
                    file.writeBytes(next.jpeg)
                    next to file.name
                }
                selected?.let { File(draftDir, it).delete() }
                selected = name
                image = next
                notice = ""
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                notice = "无法读取照片，请选择 24 MB 以内的清晰图片"
            } finally {
                camera?.delete()
                loading = false
            }
        }
    }
    val album = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { load(it) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        cameraFile?.let {
            val file = File(cameraDir, it)
            cameraFile = null
            load(if (ok) context.cameraUri(file) else null, file)
        }
    }
    return PhotoInput(image, loading || selected != null && image == null, notice,
        camera = {
            notice = ""
            try {
                cameraDir.mkdirs()
                val file = File.createTempFile("camera-", ".jpg", cameraDir)
                cameraFile = file.name
                camera.launch(context.cameraUri(file))
            } catch (_: Exception) {
                cameraFile?.let { File(cameraDir, it).delete() }
                cameraFile = null
                notice = "无法打开相机，可从相册选择"
            }
        },
        album = {
            notice = ""
            try {
                album.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            } catch (_: Exception) {
                notice = "无法打开相册，请检查系统照片选择器"
            }
        },
        dismissNotice = { notice = "" },
        clear = {
            selected?.let { File(draftDir, it).delete() }
            selected = null
            image = null
            notice = ""
        })
}

private fun Context.cameraUri(file: File) =
    FileProvider.getUriForFile(this, "$packageName.intake", file)

internal data class PhotoResult(val entry: Entry, val foods: List<PhotoFood>)

internal suspend fun analyzePhoto(
    vm: HealthViewModel, image: IntakePhoto, text: String, kind: Kind?, itemize: Boolean
): PhotoResult {
    val body = withContext(Dispatchers.Default) {
        JSONObject().put("consent", true).put("text", text.trim())
            .put("kind", kind?.wireName ?: "auto")
            .apply { if (itemize) put("itemize", true) }
            .put("timezone", TimeZone.getDefault().id)
            .put("jpeg", Base64.encodeToString(image.jpeg, Base64.NO_WRAP))
    }
    val reply = vm.request("ai/photo", body)
    val id = UUID.randomUUID().toString()
    val item = readEntry(id, reply.getString("kind"), reply.getJSONObject("data"))
    require(kind == null || kind == item.kind)
    val foods = if (itemize && item.kind == Kind.Food && reply.has("foods"))
        readPhotoFoods(reply.getJSONArray("foods")) else emptyList()
    val entry = if (item.kind == Kind.Training) item.copy(sessionId = UUID.randomUUID().toString()) else item
    return PhotoResult(entry, foods)
}
