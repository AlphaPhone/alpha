package ai.alphacompute.nativeapp.messages

import ai.alphacompute.nativeapp.common.ipc.AlphaIntentUriGrants
import ai.eliza.plugins.messages.SmsSendJournal
import android.Manifest
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.net.Uri
import android.os.Bundle
import android.telephony.SmsManager
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.SimCard
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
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
        decoder.setPostProcessor { canvas ->
            canvas.drawColor(Color.WHITE, PorterDuff.Mode.DST_OVER)
            PixelFormat.OPAQUE
        }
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

internal class CarrierComposer(val draft: MessageDraftEditor) {
    val editable get() = draft.ready && draft.conflict == null && !busy && pending == null
    var pictures by mutableStateOf<List<MmsPicture>>(emptyList())
    var lines by mutableStateOf(SmsLines(emptyList(), null, false))
    var linesLoaded by mutableStateOf(false)
    var selectedId by mutableStateOf<Int?>(null)
    var error by mutableStateOf<String?>(null)
    var busy by mutableStateOf(false)
    var review by mutableStateOf<CarrierSend?>(null)
    var pending by mutableStateOf<String?>(null)
    var discard by mutableStateOf(false)
    var canDiscard by mutableStateOf(false)
    var checkStatus: () -> Unit = {}
    var chooseLine by mutableStateOf(false)
    var capture: () -> Unit = {}
    var picker: () -> Unit = {}
    var showLines: () -> Unit = {}
    var submit: () -> Unit = {}
}

@Composable
internal fun rememberCarrierComposer(
    thread: MessageThread, text: String, revision: Long, owner: String, visit: Long,
    current: () -> Boolean, submitted: () -> Unit, changeText: (String) -> Unit,
    handoff: NewChatHandoff?,
): CarrierComposer = key(owner, visit, thread.phoneNumber) {
    val context = LocalContext.current.applicationContext
    val draft = remember {
        val id = DraftIdentity(owner, thread.phoneNumber)
        MessageDraftEditor(context, id, handoff?.forConversation(id, visit))
    }
    val supported = remember { CarrierSend.recipients(thread.phoneNumber) != null }
    val editor = remember { CarrierComposer(draft) }
    val scope = rememberCoroutineScope()
    val latestText by rememberUpdatedState(text)
    val latestChange by rememberUpdatedState(changeText)
    val latestSubmitted by rememberUpdatedState(submitted)

    fun restore(saved: MessageDraft) {
        editor.pending = saved.pending
        editor.pictures = saved.pictures
        latestChange(saved.text)
        draft.choose(saved, true)
    }

    var restoring by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(draft, draft.reload) {
        if (!supported) {
            draft.ready = true
            return@LaunchedEffect
        }
        runCatching { draft.load() }.onSuccess { saved ->
            if (saved == null || saved.empty) draft.ready = true
            else if (latestText.isNotEmpty() && latestText != saved.text) draft.conflict = saved
            else {
                restoring = saved.text
                restore(saved)
            }
        }.onFailure { draft.failure = "Could not open the saved draft." }
    }
    SideEffect {
        if (restoring == text) restoring = null
        if (supported && editor.editable && restoring == null) draft.edit(text, editor.pictures)
        editor.canDiscard = editor.pending != null || editor.pictures.isNotEmpty() || text.isNotEmpty()
    }
    if (editor.discard) {
        AlertDialog(
            onDismissRequest = { editor.discard = false },
            title = { Text("Discard draft?") },
            text = { Text(if (editor.pending == null) "Remove the saved message and photos?" else "The carrier may still deliver this message. Only the saved draft will be removed.") },
            confirmButton = {
                TextButton(onClick = {
                    editor.discard = false
                    scope.launch {
                        val pending = editor.pending
                        if (pending != null) {
                            try {
                                draft.settle(pending, clear = true)
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                editor.error = "Could not discard the draft."
                                return@launch
                            }
                        }
                        editor.pending = null
                        editor.pictures = emptyList()
                        editor.error = null
                        restoring = ""
                        latestChange("")
                        draft.retry()
                        if (supported) draft.edit("", emptyList())
                    }
                }) { Text("Discard") }
            },
            dismissButton = { TextButton(onClick = { editor.discard = false }) { Text("Cancel") } },
        )
    }
    draft.conflict?.let { saved ->
        AlertDialog(
            onDismissRequest = {},
            title = { Text("A saved draft exists") },
            text = { Text(if (saved.pending != null) "The earlier message is awaiting confirmation." else "Choose which draft to keep, including its photos.") },
            confirmButton = { TextButton(onClick = { restoring = saved.text; restore(saved) }) { Text("Use saved draft") } },
            dismissButton = {
                if (saved.pending == null) {
                    TextButton(onClick = { draft.choose(saved, false) }) { Text("Keep current draft") }
                }
            },
        )
    }
    suspend fun checkReceipt(operation: String) = checkCarrierReceipt(
        operation = operation,
        currentPending = { editor.pending },
        readStatus = {
            withContext(Dispatchers.IO) {
                try {
                    CarrierJournal.open(context).status(operation)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
            }
        },
        settle = { op, clear -> draft.settle(op, clear) },
        onConfirmed = {
            editor.pending = null
            editor.pictures = emptyList()
            editor.error = null
            restoring = ""
            latestSubmitted()
        },
        onFailed = {
            editor.pending = null
            editor.error = "Carrier reported failure. Review before sending again."
        },
        onPending = {
            editor.error = "Awaiting carrier confirmation. Checking does not send a second copy."
        },
        onError = {
            editor.error = "Could not verify carrier confirmation."
        },
    )
    editor.checkStatus = { editor.pending?.let { scope.launch { checkReceipt(it) } } }
    LaunchedEffect(editor.pending) {
        val operation = editor.pending ?: return@LaunchedEffect
        MessageDrafts.open(context).changes.collectLatest { checkReceipt(operation) }
    }
    fun refreshLines(choose: Boolean) {
        scope.launch {
            editor.lines = withContext(Dispatchers.IO) { SmsSubscriptions.read(context) }
            editor.linesLoaded = true
            editor.chooseLine = choose
        }
    }
    LaunchedEffect(Unit) { refreshLines(false) }
    LaunchedEffect(revision) { editor.review = null }
    val access = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { refreshLines(true) }
    editor.showLines = {
        if (editor.lines.hasAccess) refreshLines(true) else access.launch(Manifest.permission.READ_PHONE_STATE)
    }

    var attaching by rememberSaveable { mutableStateOf(emptyList<Uri>()) }
    var captured by rememberSaveable { mutableStateOf<String?>(null) }
    fun attach(uris: List<Uri>, capture: File? = null) {
        if (uris.isEmpty()) return
        editor.busy = true
        captured = capture?.path
        attaching = uris
    }
    LaunchedEffect(attaching) {
        val uris = attaching
        if (uris.isEmpty()) return@LaunchedEffect
        snapshotFlow { draft.ready && editor.linesLoaded }.first { it }
        editor.busy = true
        if (uris.size + editor.pictures.size > PICTURE_LIMIT) {
            editor.error = "Attach up to five photos."
        } else {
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
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                editor.error = "Choose a smaller JPEG, PNG or GIF that fits your carrier limit."
            }
        }
        captured?.let { File(it).delete() }
        captured = null
        attaching = emptyList()
        editor.busy = false
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(PICTURE_LIMIT)) { attach(it) }
    editor.picker = {
        runCatching { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
            .onFailure { editor.error = "No photo picker available." }
    }
    fun newCapture() = AlphaIntentUriGrants.CameraCapture(context, "mms-camera", "${context.packageName}.mms")
    val capture = rememberSaveable(
        saver = Saver<AlphaIntentUriGrants.CameraCapture, Bundle>(
            save = { Bundle().also(it::save) },
            restore = { saved -> newCapture().also { it.restore(saved) } },
        ),
    ) { newCapture() }
    val activity = LocalActivity.current
    DisposableEffect(capture) {
        onDispose {
            if (activity?.isChangingConfigurations != true) {
                capture.finish(false)
                captured?.let { File(it).delete() }
            }
        }
    }
    val camera = rememberLauncherForActivityResult(AlphaIntentUriGrants.ExplicitGrantTakePicture()) { ok ->
        capture.finish(ok)?.let { (uri, file) -> attach(listOf(uri), file) }
    }
    editor.capture = {
        if (!capture.launch { camera.launch(it) }) editor.error = "Could not open the camera."
    }
    val line = editor.lines.selected(editor.selectedId)
    editor.submit = {
        val recipients = CarrierSend.recipients(thread.phoneNumber)
        when {
            !editor.editable || !current() -> Unit
            draft.failure != null -> editor.error = "Save this draft before sending."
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
                        val result = withContext(NonCancellable) {
                            if (!runCatching { draft.seal(review) }.getOrDefault(false)) return@withContext null
                            val dispatch = withContext(Dispatchers.IO) {
                                review.send(context, userConfirmed = true) { job?.isActive == true && current() }
                            }
                            if (dispatch != SmsDispatchOutcome.SUBMITTED_TO_CARRIER && dispatch != SmsDispatchOutcome.UNKNOWN) {
                                if (runCatching { draft.settle(review.operation, dispatch == SmsDispatchOutcome.SENT_VIA_CARRIER) }.isFailure) {
                                    return@withContext SmsDispatchOutcome.UNKNOWN
                                }
                            }
                            dispatch
                        }
                        editor.busy = false
                        when (result) {
                            null -> editor.error = "Draft changed or could not be saved. Review again."
                            SmsDispatchOutcome.SENT_VIA_CARRIER -> {
                                editor.pictures = emptyList()
                                submitted()
                            }
                            SmsDispatchOutcome.SUBMITTED_TO_CARRIER, SmsDispatchOutcome.UNKNOWN -> editor.pending = review.operation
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

internal suspend fun checkCarrierReceipt(
    operation: String,
    currentPending: () -> String?,
    readStatus: suspend () -> String?,
    settle: suspend (String, Boolean) -> Unit,
    onConfirmed: () -> Unit,
    onFailed: () -> Unit,
    onPending: () -> Unit,
    onError: () -> Unit,
) {
    try {
        if (currentPending() != operation) return
        val status = readStatus()
        if (currentPending() != operation) return
        when (status) {
            "sent", "delivered" -> {
                settle(operation, true)
                onConfirmed()
            }
            "failed", "denied" -> {
                settle(operation, false)
                onFailed()
            }
            else -> onPending()
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        onError()
    }
}

// spec/app/messages/composer.md, "The phone says how many SIMs it has, and with more than one the owner picks one, which needs SIM access"
internal fun shouldShowInlineSimSelector(
    lines: SmsLines,
    selectedId: Int?,
    linesLoaded: Boolean = true,
): Boolean = linesLoaded && (lines.active.size > 1 || lines.selected(selectedId) == null)

internal fun shouldShowAttachmentSimOption(
    lines: SmsLines,
    selectedId: Int?,
    linesLoaded: Boolean = true,
): Boolean = linesLoaded && (!lines.hasAccess || lines.active.size > 1 || lines.selected(selectedId) == null)

@Composable
internal fun CarrierSummary(editor: CarrierComposer) {
    val draft = editor.draft
    draft.failure?.let {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = draft::retry) { Text("Retry") }
        }
    }
    if (editor.pending != null) {
        TextButton(
            onClick = editor.checkStatus,
            modifier = Modifier.padding(horizontal = 8.dp),
        ) { Text("Check status") }
    }
    editor.error?.let {
        Text(
            it,
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
        )
    }
    val showSimControl = shouldShowInlineSimSelector(editor.lines, editor.selectedId, editor.linesLoaded)
    val showDiscard = editor.canDiscard && !editor.busy && draft.ready
    if (!showSimControl && !showDiscard && editor.pictures.isEmpty()) return
    Row(
        modifier = Modifier
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (showSimControl) {
            val simLabel = editor.lines.selected(editor.selectedId)?.label ?: "Choose SIM"
            Surface(
                onClick = editor.showLines,
                enabled = !editor.busy,
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.SimCard,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(15.dp),
                    )
                    Text(
                        text = simLabel,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        if (showDiscard) {
            TextButton(onClick = { editor.discard = true }) { Text("Discard draft") }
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
                enabled = editor.editable,
            ) { Icon(Icons.Outlined.Close, "Remove photo ${index + 1}") }
        }
    }
}

@Composable
internal fun CarrierAttachmentOptions(editor: CarrierComposer, dismiss: () -> Unit) {
    val enabled = editor.editable && editor.pictures.size < PICTURE_LIMIT
    ListItem(headlineContent = {
        TextButton(onClick = { dismiss(); editor.picker() }, enabled = enabled) { Text("Choose photos") }
    })
    ListItem(headlineContent = {
        TextButton(onClick = { dismiss(); editor.capture() }, enabled = enabled) { Text("Take a photo") }
    })
    if (shouldShowAttachmentSimOption(editor.lines, editor.selectedId, editor.linesLoaded)) {
        val currentLabel = editor.lines.selected(editor.selectedId)?.label
        ListItem(
            leadingContent = { Icon(Icons.Outlined.SimCard, contentDescription = null) },
            headlineContent = { Text(if (currentLabel != null) "Switch SIM" else "Choose SIM") },
            supportingContent = currentLabel?.let { { Text(it) } },
            modifier = Modifier.clickable(enabled = !editor.busy) {
                dismiss()
                editor.showLines()
            },
        )
    }
}
