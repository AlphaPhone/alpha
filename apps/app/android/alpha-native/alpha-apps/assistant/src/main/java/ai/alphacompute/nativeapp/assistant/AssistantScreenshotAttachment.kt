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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.text.style.TextOverflow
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
    val isDocument: Boolean
        get() = !mimeType.trim().lowercase(Locale.ROOT).startsWith("image/")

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
    const val MAX_DOCUMENT_BASE64_CHARS: Int = 15 * 1024 * 1024
    const val MAX_DOCUMENT_RAW_BYTES: Int = (MAX_DOCUMENT_BASE64_CHARS / 4) * 3
    const val MAX_BATCH_BASE64_CHARS: Int = 15 * 1024 * 1024
    const val MAX_NAME_LENGTH: Int = 255
    const val DEFAULT_SINGLE_SCREENSHOT_PROMPT: String = "What's in this screenshot?"
    const val DEFAULT_MULTI_SCREENSHOT_PROMPT: String = "What's in these screenshots?"
    const val DEFAULT_SINGLE_FILE_PROMPT: String = "Summarize this file."
    const val DEFAULT_MULTI_FILE_PROMPT: String = "Summarize these files."

    val ACCEPTED_DOCUMENT_MIMES: Array<String> = arrayOf(
        "application/pdf",
        "text/plain",
        "text/csv",
        "text/comma-separated-values",
        "text/markdown",
        "text/x-markdown",
        "application/json",
    )

    val ACCEPTED_FILE_PICKER_MIMES: Array<String> = arrayOf(
        "application/pdf",
        "text/plain",
        "text/csv",
        "text/comma-separated-values",
        "text/markdown",
        "text/x-markdown",
        "application/json",
        "image/jpeg",
        "image/png",
        "image/gif",
        "image/webp",
        "image/heic",
        "image/tiff",
        "image/svg+xml",
    )

    private val SELF_CHAT_PACKAGES: Set<String> = setOf(
        "ai.alphacompute.os.overlay",
        "ai.alphacompute.native.assistant",
    )
    private val EDGE_LADDER: IntArray = intArrayOf(2048, 1600, 1280, 1024, 768)
    private val JPEG_QUALITY_LADDER: IntArray = intArrayOf(85, 72, 60)
    private val SUPPORTED_IMAGE_MIMES: Set<String> = setOf(
        "image/jpeg",
        "image/jpg",
        "image/png",
        "image/gif",
        "image/webp",
    )
    private val SUPPORTED_DOCUMENT_MIMES: Set<String> = setOf(
        "application/pdf",
        "text/plain",
        "text/csv",
        "text/markdown",
        "application/json",
    )
    private val IMAGE_EXT_REGEX = Regex("\\.(png|jpe?g|webp|heic|heif|bmp|gif|tiff?|svg)$", RegexOption.IGNORE_CASE)
    private val DOCUMENT_EXT_TO_MIME: Map<String, String> = mapOf(
        "pdf" to "application/pdf",
        "txt" to "text/plain",
        "csv" to "text/csv",
        "md" to "text/markdown",
        "markdown" to "text/markdown",
        "json" to "application/json",
    )

    fun defaultPromptForAttachments(count: Int): String =
        if (count > 1) DEFAULT_MULTI_SCREENSHOT_PROMPT else DEFAULT_SINGLE_SCREENSHOT_PROMPT

    fun defaultPromptForAttachments(attachments: List<AssistantScreenshotAttachment>): String {
        if (attachments.isEmpty()) return DEFAULT_SINGLE_SCREENSHOT_PROMPT
        val hasDocument = attachments.any { it.isDocument }
        if (!hasDocument) return defaultPromptForAttachments(attachments.size)
        return if (attachments.size > 1) DEFAULT_MULTI_FILE_PROMPT else DEFAULT_SINGLE_FILE_PROMPT
    }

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

    fun resolveSupportedDocumentMime(mimeType: String?, displayNameOrUri: String?): String? {
        val normalizedMime = mimeType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT).orEmpty()
        when (normalizedMime) {
            "application/pdf" -> return "application/pdf"
            "text/plain" -> return "text/plain"
            "text/csv", "text/comma-separated-values", "application/csv" -> return "text/csv"
            "text/markdown", "text/x-markdown" -> return "text/markdown"
            "application/json", "text/json" -> return "application/json"
        }
        if (normalizedMime.isNotEmpty() &&
            normalizedMime != "application/octet-stream" &&
            normalizedMime != "*/*"
        ) {
            return null
        }
        val cleanName = displayNameOrUri
            ?.substringBefore('?')
            ?.substringBefore('#')
            ?.substringAfterLast('/')
            ?.trim()
            .orEmpty()
        val ext = cleanName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return DOCUMENT_EXT_TO_MIME[ext]
    }

    fun isSupportedDocument(mimeType: String?, displayNameOrUri: String?): Boolean =
        resolveSupportedDocumentMime(mimeType, displayNameOrUri) != null

    fun batchFits(
        existing: List<AssistantScreenshotAttachment>,
        candidate: AssistantScreenshotAttachment,
    ): Boolean {
        if (existing.size >= MAX_ATTACHMENTS) return false
        val itemCap = if (candidate.isDocument) MAX_DOCUMENT_BASE64_CHARS else MAX_IMAGE_BASE64_CHARS
        if (candidate.base64Data.length > itemCap) return false
        val total = existing.sumOf { it.base64Data.length } + candidate.base64Data.length
        return total <= MAX_BATCH_BASE64_CHARS
    }

    internal fun decodeBatch(
        existing: List<AssistantScreenshotAttachment>,
        count: Int,
        read: (index: Int, maxRawBytes: Int) -> AssistantScreenshotAttachment?,
    ): List<AssistantScreenshotAttachment> {
        val combined = existing.toMutableList()
        var remaining = MAX_BATCH_BASE64_CHARS - existing.sumOf { it.base64Data.length }
        for (index in 0 until count) {
            if (combined.size >= MAX_ATTACHMENTS || remaining < 4) break
            val item = read(index, remaining / 4 * 3) ?: continue
            if (!batchFits(combined, item)) continue
            if (item.sourceUri != null && combined.any { it.sourceUri == item.sourceUri }) continue
            combined += item
            remaining -= item.base64Data.length
        }
        return combined.drop(existing.size)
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
        val lower = mimeType.substringBefore(';').trim().lowercase(Locale.ROOT)
        val normalized = when {
            lower == "image/jpg" -> "image/jpeg"
            lower in SUPPORTED_IMAGE_MIMES -> lower
            lower in SUPPORTED_DOCUMENT_MIMES -> lower
            else -> "image/jpeg"
        }
        val cleanBase64 = base64.replace(Regex("\\s+"), "")
        return "data:$normalized;base64,$cleanBase64"
    }

    fun sanitizeDisplayName(
        rawName: String?,
        fallbackIndex: Int = 1,
        ensureJpgExtension: Boolean = false,
        defaultStem: String = "Screenshot",
    ): String {
        val fallbackBase = if (fallbackIndex <= 1) defaultStem else "$defaultStem $fallbackIndex"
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

    fun createDocumentAttachment(
        bytes: ByteArray,
        mimeType: String?,
        rawDisplayName: String?,
        sourceUri: String? = null,
        fallbackIndex: Int = 1,
        encodeBase64: (ByteArray) -> String = { java.util.Base64.getEncoder().encodeToString(it) },
    ): AssistantScreenshotAttachment? {
        if (bytes.isEmpty() || bytes.size > MAX_DOCUMENT_RAW_BYTES) return null
        val resolvedMime = resolveSupportedDocumentMime(mimeType, rawDisplayName ?: sourceUri) ?: return null
        val base64 = encodeBase64(bytes)
        if (base64.isEmpty() || base64.length > MAX_DOCUMENT_BASE64_CHARS) return null
        val name = sanitizeDisplayName(
            rawName = rawDisplayName,
            fallbackIndex = fallbackIndex,
            ensureJpgExtension = false,
            defaultStem = "Document",
        )
        return AssistantScreenshotAttachment(
            id = "doc-${UUID.randomUUID().toString().take(8)}",
            displayName = name,
            mimeType = resolvedMime,
            base64Data = base64,
            dataUrl = buildDataUrl(resolvedMime, base64),
            width = 0,
            height = 0,
            byteSize = bytes.size,
            sourceUri = sourceUri,
        )
    }

    fun encodeBitmap(
        bitmap: Bitmap,
        displayName: String = "Screenshot.jpg",
        maxLongEdge: Int = MAX_LONG_EDGE_PX,
        maxRawBytes: Int = MAX_ENCODED_RAW_BYTES,
        sourceUri: String? = null,
    ): AssistantScreenshotAttachment? {
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return null
        val encoded = encodeBitmapAcrossEdges(bitmap, maxLongEdge, maxRawBytes) ?: return null
        val base64 = Base64.encodeToString(encoded.bytes, Base64.NO_WRAP)
        if (base64.length > MAX_IMAGE_BASE64_CHARS) return null
        val resolvedName = sanitizeDisplayName(
            rawName = displayName,
            fallbackIndex = 1,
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
            sourceUri = sourceUri,
        )
    }

    fun decodeAttachmentFromContentUri(
        context: Context,
        uri: Uri,
        fallbackIndex: Int = 1,
        suggestedDisplayName: String? = null,
        maxRawBytes: Int = MAX_DOCUMENT_RAW_BYTES,
    ): AssistantScreenshotAttachment? {
        val uriText = uri.toString()
        if (!isAllowedAttachmentUri(uriText)) return null
        val resolver = context.contentResolver
        val resolvedMime = runCatching { resolver.getType(uri) }.getOrNull()
        val metadata = queryOpenableMetadata(context, uri)
        val candidateName = metadata.displayName?.takeIf { it.isNotBlank() } ?: suggestedDisplayName
        val docMime = resolveSupportedDocumentMime(resolvedMime, candidateName ?: uriText)
        return if (docMime != null && !isImageMimeOrUri(resolvedMime, null)) {
            decodeDocumentFromContentUri(
                context = context,
                uri = uri,
                resolvedMimeOverride = docMime,
                fallbackIndex = fallbackIndex,
                suggestedDisplayName = candidateName,
                maxRawBytes = maxRawBytes,
            )
        } else {
            decodeFromContentUri(
                context = context,
                uri = uri,
                fallbackIndex = fallbackIndex,
                suggestedDisplayName = candidateName,
                maxRawBytes = minOf(maxRawBytes, MAX_ENCODED_RAW_BYTES),
            )
        }
    }

    fun decodeDocumentFromContentUri(
        context: Context,
        uri: Uri,
        resolvedMimeOverride: String? = null,
        fallbackIndex: Int = 1,
        suggestedDisplayName: String? = null,
        maxRawBytes: Int = MAX_DOCUMENT_RAW_BYTES,
    ): AssistantScreenshotAttachment? {
        val uriText = uri.toString()
        if (!isAllowedAttachmentUri(uriText)) return null
        val resolver = context.contentResolver
        val metadata = queryOpenableMetadata(context, uri)
        val limit = minOf(maxRawBytes, MAX_DOCUMENT_RAW_BYTES)
        if (limit <= 0 || metadata.declaredSize > limit.toLong()) return null
        val candidateName = metadata.displayName?.takeIf { it.isNotBlank() } ?: suggestedDisplayName
        val rawMime = resolvedMimeOverride ?: runCatching { resolver.getType(uri) }.getOrNull()
        val supportedMime = resolveSupportedDocumentMime(rawMime, candidateName ?: uriText) ?: return null

        val bytes = runCatching {
            resolver.openInputStream(uri)?.use { stream ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(16 * 1024)
                var total = 0
                while (true) {
                    val read = stream.read(buffer)
                    if (read <= 0) break
                    total += read
                    if (total > limit) return null
                    out.write(buffer, 0, read)
                }
                out.toByteArray()
            }
        }.getOrNull() ?: return null

        return createDocumentAttachment(
            bytes = bytes,
            mimeType = supportedMime,
            rawDisplayName = candidateName,
            sourceUri = uriText,
            fallbackIndex = fallbackIndex,
            encodeBase64 = { Base64.encodeToString(it, Base64.NO_WRAP) },
        )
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

        val metadata = queryOpenableMetadata(context, uri)
        if (metadata.declaredSize > MAX_SOURCE_FILE_BYTES) return null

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
                rawName = metadata.displayName?.takeIf { it.isNotBlank() } ?: suggestedDisplayName,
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

    fun formatByteSize(bytes: Int): String {
        if (bytes < 1024) return "$bytes B"
        if (bytes < 1024 * 1024) return String.format(Locale.US, "%.1f KB", bytes / 1024.0)
        return String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    }

    private data class OpenableMetadata(
        val displayName: String? = null,
        val declaredSize: Long = -1L,
    )

    private fun queryOpenableMetadata(context: Context, uri: Uri): OpenableMetadata {
        var displayName: String? = null
        var declaredSize = -1L
        runCatching {
            context.contentResolver.query(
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
        return OpenableMetadata(displayName = displayName, declaredSize = declaredSize)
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
            if (attachment.isDocument) {
                AssistantDocumentChip(
                    attachment = attachment,
                    onRemove = onRemove?.let { remove -> { remove(attachment.id) } },
                )
            } else {
                AssistantScreenshotChip(
                    attachment = attachment,
                    thumbnailSize = thumbnailSize,
                    onRemove = onRemove?.let { remove -> { remove(attachment.id) } },
                )
            }
        }
    }
}

@Composable
private fun AssistantDocumentChip(
    attachment: AssistantScreenshotAttachment,
    onRemove: (() -> Unit)?,
) {
    val isPdf = attachment.mimeType.equals("application/pdf", ignoreCase = true)
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        border = BorderStroke(
            width = 1.dp,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.72f),
        ),
        modifier = Modifier
            .height(54.dp)
            .widthIn(min = 128.dp, max = 216.dp),
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp, end = if (onRemove != null) 6.dp else 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = if (isPdf) Icons.Outlined.PictureAsPdf else Icons.Outlined.Description,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp),
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(1.dp),
            ) {
                Text(
                    text = attachment.displayName,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = AssistantScreenshotCodec.formatByteSize(attachment.byteSize),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
            if (onRemove != null) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .semantics { contentDescription = "Remove ${attachment.displayName}" }
                        .clickable(role = Role.Button, onClick = onRemove)
                        .padding(11.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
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
                    .size(48.dp)
                    .semantics { contentDescription = "Remove ${attachment.displayName}" }
                    .clickable(role = Role.Button, onClick = onRemove)
                    .padding(start = 22.dp, top = 4.dp, end = 4.dp, bottom = 22.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.inverseSurface.copy(alpha = 0.88f)),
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
