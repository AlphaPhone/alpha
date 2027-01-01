package ai.alphacompute.nativeapp.messages

import ai.alphacompute.nativeapp.common.screen.WithholdScreen
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.core.net.toUri
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun mmsSampleSize(width: Int, height: Int, maxSide: Int): Int {
    require(width > 0 && height > 0 && maxSide > 0)
    var sample = 1
    while (maxOf(width, height).toLong() > maxSide.toLong() * sample) sample = Math.multiplyExact(sample, 2)
    return sample
}

private fun loadMmsImage(context: Context, part: Long, maxSide: Int): Bitmap? = runCatching {
    val uri = "content://mms/part/$part".toUri()
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    fun decode() = checkNotNull(context.contentResolver.openInputStream(uri)).use {
        BitmapFactory.decodeStream(it, null, options)
    }
    decode()
    require(options.outMimeType in MmsInbox.imageTypes)
    options.inSampleSize = mmsSampleSize(options.outWidth, options.outHeight, maxSide)
    options.inJustDecodeBounds = false
    decode()
}.getOrNull()

@Composable
internal fun MmsMedia(media: MessageMedia) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    if (media.pendingKey != null) {
        var confirm by remember(media) { mutableStateOf(false) }
        var error by remember(media) { mutableStateOf(false) }
        TextButton(onClick = { confirm = true }) { Text("Download MMS") }
        if (confirm) {
            WithholdScreen()
            AlertDialog(
                onDismissRequest = { confirm = false },
                title = { Text("Download multimedia message?") },
                text = { Text("About ${(media.sizeBytes + 1023) / 1024} KB over the receiving SIM. Carrier charges may apply.") },
                confirmButton = {
                    TextButton(onClick = {
                        confirm = false
                        error = false
                        scope.launch {
                            error = withContext(Dispatchers.IO) { runCatching { MmsTransfer.download(context, media) }.isFailure }
                        }
                    }) { Text("Download") }
                },
                dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } },
            )
        }
        if (error) Text("Could not download. Check the default SMS app, SIM and permissions.")
    }
    var expanded by remember(media) { mutableStateOf<Long?>(null) }
    media.images.forEachIndexed { index, part ->
        val description = "Photo ${index + 1} of ${media.images.size}"
        val bitmap by produceState<Bitmap?>(null, part) {
            value = withContext(Dispatchers.IO) { loadMmsImage(context, part, 512) }
        }
        bitmap?.let {
            Image(
                it.asImageBitmap(), description,
                Modifier.widthIn(max = 220.dp).heightIn(max = 220.dp).clickable(onClickLabel = "Enlarge") { expanded = part },
            )
        } ?: TextButton(onClick = { expanded = part }) { Text(description) }
    }
    expanded?.let { part ->
        WithholdScreen()
        Dialog(onDismissRequest = { expanded = null }) {
            val bitmap by produceState<Bitmap?>(null, part) {
                value = withContext(Dispatchers.IO) { loadMmsImage(context, part, 1600) }
            }
            bitmap?.let {
                Image(it.asImageBitmap(), "Photo", Modifier.fillMaxWidth().clickable(onClickLabel = "Close") { expanded = null })
            } ?: TextButton(onClick = { expanded = null }) { Text("Close photo") }
        }
    }
}
