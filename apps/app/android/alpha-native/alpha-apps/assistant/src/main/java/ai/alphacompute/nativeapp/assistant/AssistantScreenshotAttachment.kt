package ai.alphacompute.nativeapp.assistant

import ai.alphacompute.nativeapp.common.ipc.AlphaBinderContract
import ai.alphacompute.nativeapp.common.ipc.ChatImageAttachment
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.UUID

data class AssistantScreenshotAttachment(
    val id: String,
    val displayName: String,
    val mimeType: String,
    val base64Data: String,
    val dataUrl: String,
    val width: Int,
    val height: Int,
    val byteSize: Int,
    val sourceUri: String? = null,
) {
    fun toWireImage(): ChatImageAttachment = ChatImageAttachment(
        dataUrl = dataUrl,
        base64Data = base64Data,
        mimeType = mimeType,
        name = displayName,
    )
}

data class AssistantSharePayload(
    val draftText: String,
    val suggestedDisplayName: String?,
    val imageUris: List<String>,
    val nonImageUris: List<String>,
    val isScreenshotAction: Boolean,
    val blockedSelfCapture: Boolean,
)

object AssistantScreenshotCodec {
    const val ACTION_ADD_SCREENSHOT_TO_CHAT: String = AlphaBinderContract.ACTION_ADD_SCREENSHOT_TO_CHAT
    const val EXTRA_SCREENSHOT_SOURCE_PACKAGE: String = AlphaBinderContract.EXTRA_SCREENSHOT_SOURCE_PACKAGE
    const val EXTRA_LEGACY_SOURCE_PACKAGE: String = "alpha.screenshot.sourcePackage"
    const val MAX_ATTACHMENTS: Int = 4
    const val MAX_LONG_EDGE_PX: Int = 2048
    const val MAX_SOURCE_FILE_BYTES: Long = 20L * 1024L * 1024L
    const val MAX_IMAGE_BASE64_CHARS: Int = 5 * 1024 * 1024
    const val MAX_ENCODED_RAW_BYTES: Int = (MAX_IMAGE_BASE64_CHARS / 4) * 3
    const val MAX_BATCH_BASE64_CHARS: Int = 15 * 1024 * 1024
    const val MAX_NAME_LENGTH: Int = 255
    const val DEFAULT_SINGLE_SCREENSHOT_PROMPT: String = "What's in this screenshot?"
    const val DEFAULT_MULTI_SCREENSHOT_PROMPT: String = "What's in these screenshots?"

    private val SELF_CHAT_PACKAGES: Set<String> = setOf(
        "ai.alphacompute.os.overlay",
        "ai.alphacompute.native.assistant",
    )
    private val EDGE_LADDER: IntArray = intArrayOf(2048, 1600, 1280, 1024, 768)
    private val JPEG_QUALITY_LADDER: IntArray = intArrayOf(85, 72, 60)
    private val SUPPORTED_IMAGE_MIMES: Set<String> = setOf("image/jpeg", "image/jpg", "image/png", "image/gif", "image/webp")
    private val IMAGE_EXT_REGEX = Regex("\\.(png|jpe?g|webp|heic|heif|bmp|gif|tiff?)$", RegexOption.IGNORE_CASE)

    fun defaultPromptForAttachments(count: Int): String =
        if (count > 1) DEFAULT_MULTI_SCREENSHOT_PROMPT else DEFAULT_SINGLE_SCREENSHOT_PROMPT

    fun isSelfScreenshotSource(sourcePackage: String?): Boolean {
        val clean = sourcePackage?.trim().orEmpty()
        return clean.isNotEmpty() && clean in SELF_CHAT_PACKAGES
    }

    fun isAllowedAttachmentUri(rawUri: String?): Boolean {
        val trimmed = rawUri?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.length > 2048) return false
        if (trimmed.any { it.code < 0x20 || it.code == 0x7f }) return false
        if (!trimmed.startsWith("content://", ignoreCase = true)) return false
        val afterScheme = trimmed.substring("content://".length)
        val authority = afterScheme.substringBefore('/')
        return authority.isNotBlank() && !authority.contains("..")
    }

    fun isImageMimeOrUri(mimeType: String?, rawUri: String?): Boolean {
        val mime = mimeType?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (mime.startsWith("image/")) return true
        val uri = rawUri?.trim().orEmpty()
        if (uri.isEmpty()) return false
        val stripped = uri.substringBefore('?').substringBefore('#')
        return IMAGE_EXT_REGEX.containsMatchIn(stripped) ||
            stripped.contains("/images/", ignoreCase = true) ||
            stripped.contains("screenshot", ignoreCase = true)
    }

    fun batchFits(
        existing: List<AssistantScreenshotAttachment>,
        candidate: AssistantScreenshotAttachment,
    ): Boolean {
        if (existing.size >= MAX_ATTACHMENTS) return false
        if (candidate.base64Data.length > MAX_IMAGE_BASE64_CHARS) return false
        val total = existing.sumOf { it.base64Data.length } + candidate.base64Data.length
        return total <= MAX_BATCH_BASE64_CHARS
    }

    fun computeTargetDimensions(
        srcWidth: Int,
        srcHeight: Int,
        maxLongEdge: Int = MAX_LONG_EDGE_PX,
    ): Pair<Int, Int> {
        if (srcWidth <= 0 || srcHeight <= 0 || maxLongEdge <= 0) return 1 to 1
        val longEdge = maxOf(srcWidth, srcHeight)
        if (longEdge <= maxLongEdge) return srcWidth to srcHeight
        val scale = maxLongEdge.toDouble() / longEdge.toDouble()
        return (srcWidth * scale).toInt().coerceAtLeast(1) to (srcHeight * scale).toInt().coerceAtLeast(1)
    }

    fun computeInSampleSize(
        srcWidth: Int,
        srcHeight: Int,
        maxLongEdge: Int = MAX_LONG_EDGE_PX,
    ): Int {
        if (srcWidth <= 0 || srcHeight <= 0 || maxLongEdge <= 0) return 1
        var sample = 1
        var halfW = srcWidth / 2
        var halfH = srcHeight / 2
        while (maxOf(halfW, halfH) >= maxLongEdge) {
            sample *= 2
            halfW /= 2
            halfH /= 2
        }
        return sample.coerceAtLeast(1)
    }

    fun encodeWithinBudget(
        maxRawBytes: Int = MAX_ENCODED_RAW_BYTES,
        encodeAtQuality: (Int) -> ByteArray?,
    ): ByteArray? {
        if (maxRawBytes <= 0) return null
        for (quality in JPEG_QUALITY_LADDER) {
            val encoded = encodeAtQuality(quality) ?: continue
            if (encoded.isNotEmpty() && encoded.size <= maxRawBytes) {
                return encoded
            }
        }
        return null
    }

    fun buildDataUrl(mimeType: String, base64: String): String {
        val lower = mimeType.trim().lowercase(Locale.ROOT)
        val normalized = when {
            lower == "image/jpg" -> "image/jpeg"
            lower in SUPPORTED_IMAGE_MIMES -> lower
            else -> "image/jpeg"
        }
        val cleanBase64 = base64.replace(Regex("\\s+"), "")
        return "data:$normalized;base64,$cleanBase64"
    }

    fun sanitizeDisplayName(rawName: String?, fallbackIndex: Int = 1, ensureJpgExtension: Boolean = false): String {
        val fallbackBase = if (fallbackIndex <= 1) "Screenshot" else "Screenshot $fallbackIndex"
        val cleaned = rawName
            ?.substringAfterLast('/')
            ?.substringAfterLast('\\')
            ?.filter { it.code in 0x20..0x7e }
            ?.trim()
            .orEmpty()
            .ifEmpty { fallbackBase }
        if (!ensureJpgExtension) {
            return cleaned.take(MAX_NAME_LENGTH)
        }
        val stem = cleaned.replace(Regex("\\.[^.]+$"), "").ifEmpty { fallbackBase }.take(MAX_NAME_LENGTH - 4)
        return "$stem.jpg"
    }

    fun decodeFromContentUri(
        context: Context,
        uri: Uri,
        maxLongEdge: Int = MAX_LONG_EDGE_PX,
        maxRawBytes: Int = MAX_ENCODED_RAW_BYTES,
        fallbackIndex: Int = 1,
        suggestedDisplayName: String? = null,
    ): AssistantScreenshotAttachment? {
        val uriText = uri.toString()
        if (!isAllowedAttachmentUri(uriText)) return null
        val resolver = context.contentResolver

        var displayName: String? = null
        var declaredSize: Long = -1L
        runCatching {
            resolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameIdx >= 0) displayName = cursor.getString(nameIdx)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) declaredSize = cursor.getLong(sizeIdx)
                }
            }
        }
        if (declaredSize > MAX_SOURCE_FILE_BYTES) return null

        val orientation = runCatching {
            resolver.openInputStream(uri)?.use { stream ->
                ExifInterface(stream).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL,
                )
            } ?: ExifInterface.ORIENTATION_NORMAL
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val boundsRead = runCatching {
            resolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, bounds)
                true
            } ?: false
        }.getOrDefault(false)
        if (!boundsRead || bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        val decodeOptions = BitmapFactory.Options().apply {
            inSampleSize = computeInSampleSize(bounds.outWidth, bounds.outHeight, maxLongEdge)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val sampled = runCatching {
            resolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, decodeOptions)
            }
        }.getOrNull() ?: return null

        var oriented: Bitmap = sampled
        try {
            oriented = applyExifOrientation(sampled, orientation)
            val encoded = encodeBitmapAcrossEdges(oriented, maxLongEdge, maxRawBytes) ?: return null
            val base64 = Base64.encodeToString(encoded.bytes, Base64.NO_WRAP)
            if (base64.length > MAX_IMAGE_BASE64_CHARS) return null
            val resolvedName = sanitizeDisplayName(
                rawName = displayName?.takeIf { it.isNotBlank() } ?: suggestedDisplayName,
                fallbackIndex = fallbackIndex,
                ensureJpgExtension = true,
            )
            return AssistantScreenshotAttachment(
                id = "shot-${UUID.randomUUID().toString().take(8)}",
                displayName = resolvedName,
                mimeType = "image/jpeg",
                base64Data = base64,
                dataUrl = buildDataUrl("image/jpeg", base64),
                width = encoded.width,
                height = encoded.height,
                byteSize = encoded.bytes.size,
                sourceUri = uriText,
            )
        } finally {
            if (oriented !== sampled && !oriented.isRecycled) {
                oriented.recycle()
            }
            if (!sampled.isRecycled) {
                sampled.recycle()
            }
        }
    }

    private data class EncodedImage(
        val bytes: ByteArray,
        val width: Int,
        val height: Int,
    )

    private fun encodeBitmapAcrossEdges(
        bitmap: Bitmap,
        maxLongEdge: Int,
        maxRawBytes: Int,
    ): EncodedImage? {
        val candidateEdges = buildList {
            add(maxLongEdge)
            for (edge in EDGE_LADDER) {
                if (edge < maxLongEdge) add(edge)
            }
        }.distinct()

        for (edge in candidateEdges) {
            val (targetW, targetH) = computeTargetDimensions(bitmap.width, bitmap.height, edge)
            val candidate = if (bitmap.width != targetW || bitmap.height != targetH) {
                Bitmap.createScaledBitmap(bitmap, targetW, targetH, true)
            } else {
                bitmap
            }
            try {
                val jpegBytes = encodeWithinBudget(maxRawBytes) { quality ->
                    val out = ByteArrayOutputStream()
                    if (candidate.compress(Bitmap.CompressFormat.JPEG, quality, out)) out.toByteArray() else null
                }
                if (jpegBytes != null) {
                    return EncodedImage(jpegBytes, candidate.width, candidate.height)
                }
            } finally {
                if (candidate !== bitmap && !candidate.isRecycled) {
                    candidate.recycle()
                }
            }
        }
        return null
    }

    private fun applyExifOrientation(bitmap: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.preScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.preScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f)
                matrix.preScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f)
                matrix.preScale(-1f, 1f)
            }
            else -> return bitmap
        }
        return runCatching {
            Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        }.getOrDefault(bitmap)
    }
}

@Composable
internal fun AssistantScreenshotStrip(
    attachments: List<AssistantScreenshotAttachment>,
    onRemove: ((String) -> Unit)? = null,
    thumbnailSize: Dp = 64.dp,
    modifier: Modifier = Modifier,
) {
    if (attachments.isEmpty()) return

    LazyRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        contentPadding = PaddingValues(vertical = 2.dp),
    ) {
        items(attachments, key = { it.id }) { attachment ->
            AssistantScreenshotChip(
                attachment = attachment,
                thumbnailSize = thumbnailSize,
                onRemove = onRemove?.let { remove -> { remove(attachment.id) } },
            )
        }
    }
}

@Composable
private fun AssistantScreenshotChip(
    attachment: AssistantScreenshotAttachment,
    thumbnailSize: Dp,
    onRemove: (() -> Unit)?,
) {
    val preview = remember(attachment.id, attachment.base64Data) {
        decodeAssistantPreviewBitmap(attachment.base64Data)
    }
    val shape = RoundedCornerShape(14.dp)

    Box(modifier = Modifier.size(thumbnailSize)) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            shape = shape,
            color = MaterialTheme.colorScheme.surfaceContainerHighest,
            border = BorderStroke(
                width = 1.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.72f),
            ),
            tonalElevation = 1.dp,
        ) {
            if (preview != null) {
                Image(
                    bitmap = preview,
                    contentDescription = attachment.displayName,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(shape),
                )
            } else {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Image,
                        contentDescription = attachment.displayName,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(24.dp),
                    )
                }
            }
        }

        if (onRemove != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(4.dp)
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.inverseSurface.copy(alpha = 0.88f))
                    .semantics { contentDescription = "Remove ${attachment.displayName}" }
                    .clickable(role = Role.Button, onClick = onRemove),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.inverseOnSurface,
                    modifier = Modifier.size(13.dp),
                )
            }
        }
    }
}

private fun decodeAssistantPreviewBitmap(base64Data: String): ImageBitmap? = runCatching {
    if (base64Data.isBlank()) return null
    val bytes = Base64.decode(base64Data, Base64.DEFAULT)
    if (bytes.isEmpty()) return null
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
}.getOrNull()
