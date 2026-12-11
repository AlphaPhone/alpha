package ai.alphacompute.nativeapp.messages

import ai.eliza.plugins.messages.SmsSendJournal
import android.Manifest
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.telephony.SmsManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val PICTURE_LIMIT = SmsSendJournal.MAX_MMS_ATTACHMENTS

private fun decodePicture(context: Context, uri: Uri, budget: Int): MmsPicture {
    require(uri.scheme == "content" && budget > 0)
    val resolver = context.contentResolver
    val input = checkNotNull(resolver.openInputStream(uri)).use { stream ->
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = stream.read(buffer)
            if (count < 0) break
            require(count > 0 && output.size() + count <= 16 * 1024 * 1024)
            output.write(buffer, 0, count)
        }
        output.toByteArray()
    }
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(input, 0, input.size, bounds)
    require(bounds.outMimeType in SmsSendJournal.MMS_TYPES && bounds.outWidth > 0 && bounds.outHeight > 0)
    if (bounds.outMimeType == "image/gif") {
        require(input.size <= budget)
        return MmsPicture("image/gif", input)
    }
    val image = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(input))) { decoder, info, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        decoder.setTargetSampleSize(mmsSampleSize(info.size.width, info.size.height, 1600))
    }
    try {
        for (quality in listOf(92, 78, 60, 40)) {
            val encoded = ByteArrayOutputStream()
            check(image.compress(Bitmap.CompressFormat.JPEG, quality, encoded))
            if (encoded.size() <= budget) return MmsPicture("image/jpeg", encoded.toByteArray())
        }
        error("Picture too large")
    } finally {
        image.recycle()
    }
}

internal class CarrierComposer {
    var pictures by mutableStateOf<List<MmsPicture>>(emptyList())
    var lines by mutableStateOf(SmsLines(emptyList(), null, false))
    var selectedId by mutableStateOf<Int?>(null)
    var error by mutableStateOf<String?>(null)
    var busy by mutableStateOf(false)
    var review by mutableStateOf<CarrierSend?>(null)
    var unknown by mutableStateOf<CarrierSend?>(null)
    var chooseLine by mutableStateOf(false)
    var captured: File? = null
    var capture: () -> Unit = {}
    var picker: () -> Unit = {}
    var showLines: () -> Unit = {}
    var submit: () -> Unit = {}
}

@Composable
internal fun rememberCarrierComposer(
    thread: MessageThread, text: String, revision: Long, current: () -> Boolean, submitted: () -> Unit,
): CarrierComposer = key(thread.phoneNumber) {
    val editor = remember { CarrierComposer() }
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    fun refreshLines(choose: Boolean) {
        scope.launch {
            editor.lines = withContext(Dispatchers.IO) { SmsSubscriptions.read(context) }
            editor.chooseLine = choose
        }
    }
    LaunchedEffect(Unit) { refreshLines(false) }
    LaunchedEffect(revision) { editor.review = null }
    val access = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { refreshLines(true) }
    editor.showLines = {
        if (editor.lines.hasAccess) refreshLines(true) else access.launch(Manifest.permission.READ_PHONE_STATE)
    }

    fun attach(uris: List<Uri>, capture: File? = null) {
        if (uris.isEmpty()) return
        if (uris.size + editor.pictures.size > PICTURE_LIMIT) {
            editor.error = "Attach up to five photos."
            capture?.delete()
            return
        }
        editor.busy = true
        scope.launch {
            try {
                val loaded = withContext(Dispatchers.IO) {
                    val limit = editor.lines.selected(editor.selectedId)?.let {
                        SmsSubscriptions.manager(context, it.id).carrierConfigValues
                            .getInt(SmsManager.MMS_CONFIG_MAX_MESSAGE_SIZE, SmsSendJournal.MAX_MMS_BYTES)
                    } ?: SmsSendJournal.MAX_MMS_BYTES
                    val remaining = minOf(limit, SmsSendJournal.MAX_MMS_BYTES) - 8192 - editor.pictures.sumOf { it.bytes.size }
                    uris.map { decodePicture(context, it, remaining / uris.size) }
                }
                editor.pictures = editor.pictures + loaded
                editor.error = null
            } catch (error: Exception) {
                editor.error = "Choose a smaller JPEG, PNG or GIF that fits your carrier limit."
            } finally {
                capture?.delete()
                editor.busy = false
            }
        }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(PICTURE_LIMIT)) { attach(it) }
    editor.picker = {
        runCatching { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
            .onFailure { editor.error = "No photo picker available." }
    }
    fun captureUri(file: File) = FileProvider.getUriForFile(context, "${context.packageName}.mms", file)
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        editor.captured?.let { file ->
            editor.captured = null
            if (ok) attach(listOf(captureUri(file)), file) else file.delete()
        }
    }
    editor.capture = {
        runCatching {
            val directory = File(context.cacheDir, "mms-camera").apply { mkdirs() }
            directory.listFiles()?.forEach { if (System.currentTimeMillis() - it.lastModified() > 3_600_000) it.delete() }
            val file = File.createTempFile("photo-", ".jpg", directory)
            editor.captured = file
            camera.launch(captureUri(file))
        }.onFailure {
            editor.captured?.delete()
            editor.captured = null
            editor.error = "Could not open the camera."
        }
    }
    val line = editor.lines.selected(editor.selectedId)
    editor.submit = {
        val recipients = CarrierSend.recipients(thread.phoneNumber)
        when {
            editor.busy || !current() -> Unit
            editor.unknown != null -> {
                val operation = checkNotNull(editor.unknown).operation
                scope.launch {
                    val status = withContext(Dispatchers.IO) { runCatching { CarrierJournal.open(context).status(operation) }.getOrNull() }
                    when (status) {
                        "sent", "delivered", "submitted" -> {
                            editor.unknown = null
                            editor.pictures = emptyList()
                            editor.error = null
                            if (current()) submitted()
                        }
                        "failed", "denied" -> {
                            editor.unknown = null
                            editor.error = "Carrier reported failure. Review before sending again."
                        }
                        else -> editor.error = "Still awaiting carrier confirmation. No second copy sent."
                    }
                }
            }
            line == null -> refreshLines(true)
            recipients == null -> editor.error = "Use one to ten distinct phone numbers separated by commas."
            text.length > SmsSendJournal.MAX_BODY -> editor.error = "Shorten the message to 1,600 characters."
            else -> editor.review = CarrierSend(recipients, text.trim(), line, editor.selectedId, editor.pictures)
        }
    }

    if (editor.chooseLine) {
        AlertDialog(
            onDismissRequest = { editor.chooseLine = false },
            title = { Text("Choose SIM") },
            text = {
                Column {
                    if (editor.lines.default != null) {
                        TextButton(onClick = { editor.selectedId = null; editor.chooseLine = false }) { Text("Use system default") }
                    }
                    editor.lines.active.forEach {
                        TextButton(onClick = { editor.selectedId = it.id; editor.chooseLine = false }) { Text(it.label) }
                    }
                    if (editor.lines.active.isEmpty()) {
                        Text("Allow phone access to list SIMs, or choose the default SMS SIM in Settings.")
                    }
                }
            },
            confirmButton = { TextButton(onClick = { editor.chooseLine = false }) { Text("Close") } },
        )
    }
    editor.review?.let { review ->
        val transport = if (review.mms) "MMS" else "SMS"
        AlertDialog(
            onDismissRequest = { editor.review = null },
            title = { Text("Send $transport?") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text("To ${review.recipients.joinToString(", ")}")
                    Text(review.line.label)
                    if (review.pictures.isNotEmpty()) Text("Photos · ${review.pictures.size}")
                    if (review.text.isNotEmpty()) Text(review.text)
                    Text("Carrier charges may apply.")
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (editor.busy || editor.review !== review || !current()) return@TextButton
                    editor.review = null
                    editor.busy = true
                    editor.error = null
                    scope.launch {
                        val job = coroutineContext[Job]
                        val result = withContext(Dispatchers.IO) {
                            review.send(context, userConfirmed = true) { job?.isActive == true && current() }
                        }
                        editor.busy = false
                        when (result) {
                            SmsDispatchOutcome.SENT_VIA_CARRIER, SmsDispatchOutcome.SUBMITTED_TO_CARRIER -> {
                                editor.pictures = emptyList()
                                submitted()
                            }
                            SmsDispatchOutcome.UNKNOWN -> {
                                editor.unknown = review
                                editor.error = "Confirmation unavailable. Send checks status without re-sending."
                            }
                            SmsDispatchOutcome.BLOCKED_NO_PERMISSION -> editor.error = "Allow SMS and choose Messages as the default SMS app."
                            SmsDispatchOutcome.BLOCKED_SIM -> {
                                editor.error = "SIM changed. Choose a SIM and review again."
                                refreshLines(true)
                            }
                            SmsDispatchOutcome.BLOCKED_CALL -> editor.error = "Finish the call before sending."
                            else -> editor.error = "Could not send. Check the SIM, message length and attachment size."
                        }
                    }
                }) { Text("Send $transport") }
            },
            dismissButton = { TextButton(onClick = { editor.review = null }) { Text("Cancel") } },
        )
    }
    editor
}

@Composable
internal fun CarrierSummary(editor: CarrierComposer) {
    editor.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        TextButton(onClick = editor.showLines, enabled = !editor.busy) {
            Text(editor.lines.selected(editor.selectedId)?.label ?: "Choose SIM")
        }
        editor.pictures.forEachIndexed { index, picture ->
            val image = remember(picture) {
                val bytes = picture.bytes
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                opts.inJustDecodeBounds = false
                opts.inSampleSize = mmsSampleSize(opts.outWidth, opts.outHeight, 96)
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)?.asImageBitmap()
            }
            image?.let { Image(it, "Photo ${index + 1}", Modifier.size(48.dp)) }
            IconButton(
                onClick = { editor.pictures = editor.pictures - picture },
                enabled = !editor.busy && editor.unknown == null,
            ) { Icon(Icons.Outlined.Close, "Remove photo ${index + 1}") }
        }
    }
}

@Composable
internal fun CarrierAttachmentOptions(editor: CarrierComposer, dismiss: () -> Unit) {
    val enabled = !editor.busy && editor.pictures.size < PICTURE_LIMIT && editor.unknown == null
    ListItem(headlineContent = {
        TextButton(onClick = { dismiss(); editor.picker() }, enabled = enabled) { Text("Choose photos") }
    })
    ListItem(headlineContent = {
        TextButton(onClick = { dismiss(); editor.capture() }, enabled = enabled) { Text("Take a photo") }
    })
}
