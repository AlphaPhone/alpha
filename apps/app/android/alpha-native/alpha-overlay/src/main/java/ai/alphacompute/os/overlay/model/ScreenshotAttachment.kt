package ai.alphacompute.os.overlay.model

import ai.alphacompute.os.overlay.ipc.AlphaOverlayBrokerProtocol
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.UUID

/** Bounded, vision-ready screenshot or image attachment unified with Alpha Photos-to-Chat. */
data class ScreenshotAttachment(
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
    val isImage: Boolean
        get() = mimeType.startsWith("image/", ignoreCase = true)

    fun toWireImage(): AlphaOverlayBrokerProtocol.OverlayImageAttachment =
        AlphaOverlayBrokerProtocol.OverlayImageAttachment(
            data = base64Data,
            mimeType = mimeType,
            name = displayName,
        )
}

/** Parsed intent payload for "Add to chat" or Share Sheet image handoffs into Ask Alpha. */
data class ScreenshotIntentPayload(
    val imageUris: List<String>,
    val nonImageUris: List<String>,
    val draftText: String,
    val suggestedDisplayName: String?,
    val isScreenshotAction: Boolean,
    val blockedSelfCapture: Boolean,
) {
    val allAttachmentUris: List<String>
        get() = imageUris + nonImageUris
}

/**
 * Pure-Kotlin and Android codec aligned with `spec/app/assistant/attachments.md` and
 * `apps/app/src/assistant/attachments.vibe`: up to 4 images, 20 MiB intake, 5 MiB base64 per image,
 * edge ladder `[2048, 1600, 1280, 1024, 768]`, quality ladder `[85, 72, 60]`, and 15 MiB batch budget.
 */
object ScreenshotAttachmentCodec {
    const val ACTION_ADD_SCREENSHOT_TO_CHAT: String = "ai.alphacompute.action.ADD_SCREENSHOT_TO_CHAT"
    const val EXTRA_SCREENSHOT_SOURCE_PACKAGE: String = "ai.alphacompute.extra.SCREENSHOT_SOURCE_PACKAGE"
    const val EXTRA_LEGACY_SOURCE_PACKAGE: String = "alpha.screenshot.sourcePackage"
    const val MAX_ATTACHMENTS: Int = 4
    const val MAX_LONG_EDGE_PX: Int = 2048
    const val MAX_SOURCE_FILE_BYTES: Long = 20L * 1024L * 1024L
    const val MAX_IMAGE_BASE64_CHARS: Int = 5 * 1024 * 1024
    const val MAX_ENCODED_RAW_BYTES: Int = (MAX_IMAGE_BASE64_CHARS / 4) * 3
    const val MAX_FILE_BASE64_CHARS: Int = 15 * 1024 * 1024
    const val MAX_DOCUMENT_RAW_BYTES: Int = (MAX_FILE_BASE64_CHARS / 4) * 3
    const val MAX_BATCH_BASE64_CHARS: Int = 15 * 1024 * 1024
    const val MAX_NAME_LENGTH: Int = 255
    const val DEFAULT_SINGLE_SCREENSHOT_PROMPT: String = "What's in this screenshot?"
    const val DEFAULT_MULTI_SCREENSHOT_PROMPT: String = "What's in these screenshots?"
    const val DEFAULT_SINGLE_FILE_PROMPT: String = "Summarize this attachment."
    const val DEFAULT_MULTI_FILE_PROMPT: String = "Summarize these attachments."

    private val SELF_CHAT_PACKAGES: Set<String> = setOf(
        "ai.alphacompute.os.overlay",
        "ai.alphacompute.native.assistant",
    )
    private val EDGE_LADDER: IntArray = intArrayOf(2048, 1600, 1280, 1024, 768)
    private val JPEG_QUALITY_LADDER: IntArray = intArrayOf(85, 72, 60)
    private val SUPPORTED_IMAGE_MIMES: Set<String> = setOf("image/jpeg", "image/jpg", "image/png", "image/gif", "image/webp")
    val SUPPORTED_DOCUMENT_MIMES: Set<String> = setOf(
        "application/pdf",
        "text/plain",
        "text/csv",
        "text/markdown",
        "application/json",
    )
    private val DATA_URL_REGEX = Regex("^data:(image/(?:jpeg|jpg|png|gif|webp));base64,([A-Za-z0-9+/=]+)$", RegexOption.IGNORE_CASE)
    private val IMAGE_EXT_REGEX = Regex("\\.(png|jpe?g|webp|heic|heif|bmp|gif|tiff?|svg)$", RegexOption.IGNORE_CASE)

    fun defaultPromptForAttachments(count: Int): String =
        if (count > 1) DEFAULT_MULTI_SCREENSHOT_PROMPT else DEFAULT_SINGLE_SCREENSHOT_PROMPT

    fun defaultPromptForAttachments(attachments: List<ScreenshotAttachment>): String {
        if (attachments.isEmpty()) return DEFAULT_SINGLE_SCREENSHOT_PROMPT
        val allImages = attachments.all { it.isImage }
        return if (allImages) {
            defaultPromptForAttachments(attachments.size)
        } else if (attachments.size > 1) {
            DEFAULT_MULTI_FILE_PROMPT
        } else {
            DEFAULT_SINGLE_FILE_PROMPT
        }
    }

    fun normalizeDocumentMimeType(rawMime: String?, displayName: String? = null): String? {
        val lowerMime = rawMime?.trim()?.lowercase(Locale.ROOT).orEmpty()
        when (lowerMime) {
            "application/pdf" -> return "application/pdf"
            "text/plain" -> return "text/plain"
            "text/csv", "application/csv" -> return "text/csv"
            "text/markdown", "text/x-markdown" -> return "text/markdown"
            "application/json", "text/json" -> return "application/json"
        }
        val lowerName = displayName?.trim()?.lowercase(Locale.ROOT).orEmpty()
        return when {
            lowerName.endsWith(".pdf") -> "application/pdf"
            lowerName.endsWith(".txt") -> "text/plain"
            lowerName.endsWith(".csv") -> "text/csv"
            lowerName.endsWith(".md") || lowerName.endsWith(".markdown") -> "text/markdown"
            lowerName.endsWith(".json") -> "application/json"
            else -> null
        }
    }

    fun isSupportedDocumentMime(rawMime: String?, displayName: String? = null): Boolean =
        normalizeDocumentMimeType(rawMime, displayName) != null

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

    fun batchFits(existing: List<ScreenshotAttachment>, candidate: ScreenshotAttachment): Boolean {
        if (existing.size >= MAX_ATTACHMENTS) return false
        val perFileCap = if (candidate.isImage) MAX_IMAGE_BASE64_CHARS else MAX_FILE_BASE64_CHARS
        if (candidate.base64Data.length > perFileCap) return false
        val total = existing.sumOf { it.base64Data.length } + candidate.base64Data.length
        return total <= MAX_BATCH_BASE64_CHARS
    }

    fun parseIncomingIntent(
        action: String?,
        mimeType: String?,
        subject: String?,
        text: String?,
        streamUris: List<String>,
        sourcePackage: String? = null,
        trustedPrompt: String? = null,
    ): ScreenshotIntentPayload? {
        val isScreenshotAction = action == ACTION_ADD_SCREENSHOT_TO_CHAT
        val isSendAction = action == "android.intent.action.SEND" || action == "android.intent.action.SEND_MULTIPLE"
        val isAssistWithStreams = (
            action == "ai.alphacompute.os.overlay.ASK_ALPHA" ||
                action == "ai.alphacompute.alphaphone.TEXT_ASK" ||
                action == "android.intent.action.ASSIST"
            ) && streamUris.isNotEmpty()
        if (!isScreenshotAction && !isSendAction && !isAssistWithStreams) return null

        val cleanSubject = subject?.trim().orEmpty()
        val cleanText = text?.trim().orEmpty().ifEmpty {
            if (isAssistWithStreams) trustedPrompt?.trim().orEmpty() else ""
        }

        val validUris = streamUris
            .map { it.trim() }
            .filter { isAllowedAttachmentUri(it) }
            .distinct()
            .take(MAX_ATTACHMENTS)

        if (isScreenshotAction && isSelfScreenshotSource(sourcePackage)) {
            return ScreenshotIntentPayload(
                imageUris = emptyList(),
                nonImageUris = emptyList(),
                draftText = cleanText,
                suggestedDisplayName = cleanSubject.takeIf { it.isNotEmpty() },
                isScreenshotAction = true,
                blockedSelfCapture = true,
            )
        }

        val imageUris = mutableListOf<String>()
        val nonImageUris = mutableListOf<String>()
        for (uri in validUris) {
            if (isScreenshotAction || isImageMimeOrUri(mimeType, uri)) {
                imageUris += uri
            } else {
                nonImageUris += uri
            }
        }

        val draftText = if (isScreenshotAction || imageUris.isNotEmpty() || nonImageUris.isNotEmpty()) {
            cleanText
        } else {
            when {
                cleanSubject.isNotEmpty() && cleanText.isNotEmpty() && !cleanText.startsWith(cleanSubject) ->
                    "$cleanSubject\n$cleanText"
                cleanText.isNotEmpty() -> cleanText
                else -> cleanSubject
            }
        }

        if (imageUris.isEmpty() && nonImageUris.isEmpty() && draftText.isEmpty()) {
            return null
        }

        return ScreenshotIntentPayload(
            imageUris = imageUris,
            nonImageUris = nonImageUris,
            draftText = draftText,
            suggestedDisplayName = cleanSubject.takeIf { it.isNotEmpty() },
            isScreenshotAction = isScreenshotAction,
            blockedSelfCapture = false,
        )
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
        val targetW = (srcWidth * scale).toInt().coerceAtLeast(1)
        val targetH = (srcHeight * scale).toInt().coerceAtLeast(1)
        return targetW to targetH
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
        val normalized = normalizeMimeType(mimeType)
        val cleanBase64 = base64.replace(Regex("\\s+"), "")
        return "data:$normalized;base64,$cleanBase64"
    }

    fun isValidImageDataUrl(raw: String?): Boolean {
        val trimmed = raw?.trim().orEmpty()
        return DATA_URL_REGEX.matches(trimmed)
    }

    fun normalizeMimeType(rawMime: String?): String {
        val lower = rawMime?.trim()?.lowercase(Locale.ROOT).orEmpty()
        return when {
            lower == "image/jpg" -> "image/jpeg"
            lower in SUPPORTED_IMAGE_MIMES -> lower
            else -> "image/jpeg"
        }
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

    /** Decodes, EXIF-orients, downscales, and JPEG-encodes one bounded screenshot from a content URI. */
    fun decodeFromContentUri(
        context: Context,
        uri: Uri,
        maxLongEdge: Int = MAX_LONG_EDGE_PX,
        maxRawBytes: Int = MAX_ENCODED_RAW_BYTES,
        fallbackIndex: Int = 1,
        suggestedDisplayName: String? = null,
    ): ScreenshotAttachment? {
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
            return ScreenshotAttachment(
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

    /** Decodes either an image or supported document (`pdf/txt/csv/md/json`) from a content URI. */
    fun decodeAttachmentFromContentUri(
        context: Context,
        uri: Uri,
        fallbackIndex: Int = 1,
        suggestedDisplayName: String? = null,
    ): ScreenshotAttachment? {
        val uriText = uri.toString()
        if (!isAllowedAttachmentUri(uriText)) return null
        val resolver = context.contentResolver
        val rawMime = runCatching { resolver.getType(uri) }.getOrNull()
        val displayName = queryDisplayName(context, uri) ?: suggestedDisplayName
        val docMime = normalizeDocumentMimeType(rawMime, displayName)
        if (docMime != null) {
            return decodeDocumentFromContentUri(
                context = context,
                uri = uri,
                resolvedMimeType = docMime,
                fallbackIndex = fallbackIndex,
                suggestedDisplayName = displayName,
            )
        }
        return decodeFromContentUri(
            context = context,
            uri = uri,
            fallbackIndex = fallbackIndex,
            suggestedDisplayName = displayName,
        )
    }

    /** Reads and base64-encodes a bounded OG document (`pdf/txt/csv/md/json`, <= 15 MiB base64). */
    fun decodeDocumentFromContentUri(
        context: Context,
        uri: Uri,
        resolvedMimeType: String? = null,
        fallbackIndex: Int = 1,
        suggestedDisplayName: String? = null,
    ): ScreenshotAttachment? {
        val uriText = uri.toString()
        if (!isAllowedAttachmentUri(uriText)) return null
        val resolver = context.contentResolver
        val rawMime = resolvedMimeType ?: runCatching { resolver.getType(uri) }.getOrNull()
        val queriedName = queryDisplayName(context, uri) ?: suggestedDisplayName
        val mimeType = normalizeDocumentMimeType(rawMime, queriedName) ?: return null
        val rawBytes = runCatching {
            resolver.openInputStream(uri)?.use { stream ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(8192)
                var total = 0
                while (true) {
                    val read = stream.read(buf)
                    if (read <= 0) break
                    total += read
                    if (total > MAX_DOCUMENT_RAW_BYTES) return@use null
                    out.write(buf, 0, read)
                }
                out.toByteArray()
            }
        }.getOrNull() ?: return null
        if (rawBytes.isEmpty()) return null
        val base64 = Base64.encodeToString(rawBytes, Base64.NO_WRAP)
        if (base64.length > MAX_FILE_BASE64_CHARS) return null
        val ext = when (mimeType) {
            "application/pdf" -> "pdf"
            "text/csv" -> "csv"
            "text/markdown" -> "md"
            "application/json" -> "json"
            else -> "txt"
        }
        val cleanName = sanitizeDisplayName(
            rawName = queriedName?.takeIf { it.isNotBlank() } ?: "Document_$fallbackIndex.$ext",
            fallbackIndex = fallbackIndex,
            ensureJpgExtension = false,
        )
        return ScreenshotAttachment(
            id = "doc-${UUID.randomUUID().toString().take(8)}",
            displayName = cleanName,
            mimeType = mimeType,
            base64Data = base64,
            dataUrl = "data:$mimeType;base64,$base64",
            width = 0,
            height = 0,
            byteSize = rawBytes.size,
            sourceUri = uriText,
        )
    }

    /** Encodes a captured camera bitmap directly into a bounded JPEG attachment (<= 2048px, 5 MiB base64). */
    fun encodeBitmapAsAttachment(
        bitmap: Bitmap,
        displayName: String = "Photo.jpg",
        fallbackIndex: Int = 1,
    ): ScreenshotAttachment? {
        val encoded = encodeBitmapAcrossEdges(bitmap, MAX_LONG_EDGE_PX, MAX_ENCODED_RAW_BYTES) ?: return null
        val base64 = Base64.encodeToString(encoded.bytes, Base64.NO_WRAP)
        if (base64.length > MAX_IMAGE_BASE64_CHARS) return null
        val cleanName = sanitizeDisplayName(
            rawName = displayName,
            fallbackIndex = fallbackIndex,
            ensureJpgExtension = true,
        )
        return ScreenshotAttachment(
            id = "photo-${UUID.randomUUID().toString().take(8)}",
            displayName = cleanName,
            mimeType = "image/jpeg",
            base64Data = base64,
            dataUrl = buildDataUrl("image/jpeg", base64),
            width = encoded.width,
            height = encoded.height,
            byteSize = encoded.bytes.size,
            sourceUri = null,
        )
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null,
        )?.use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0) cursor.getString(idx)?.takeIf { it.isNotBlank() } else null
        }
    }.getOrNull()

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
