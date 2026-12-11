package ai.alphacompute.nativeapp.inbox

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import java.util.Base64
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

const val MAX_ATTACHMENT_BYTES: Int = 5 * 1024 * 1024
const val MAX_ATTACHMENT_BASE64_CHARS: Int = 7_200_000

sealed interface AttachmentSaveResult {
    data class Saved(val displayName: String) : AttachmentSaveResult
    data class Failed(val reason: String) : AttachmentSaveResult
}

interface InboxAttachmentSink {
    suspend fun saveToDownloads(
        fileName: String,
        mimeType: String,
        bytes: ByteArray,
    ): AttachmentSaveResult
}

object InboxAttachmentUtils {
    private const val MAX_FILENAME_CHARS = 120
    private val safeMimeRegex = Regex("""^[a-z0-9][a-z0-9!#$&^_.+-]{0,63}/[a-z0-9][a-z0-9!#$&^_.+-]{0,63}$""")
    private val safeExtRegex = Regex("""^[a-zA-Z0-9]{1,12}$""")
    private val forbiddenCharsRegex = Regex("""[<>:"|?*/\\]""")
    private val whitespaceRegex = Regex("""\s+""")

    fun sanitizeAttachmentFileName(rawName: String?, fallbackMimeType: String? = null): String {
        val noControl = rawName.orEmpty().filterNot { it.code < 0x20 || it.code == 0x7F }
        val segments = noControl.split('/', '\\')
            .map { it.trim() }
            .filter { it.isNotEmpty() && it != "." && it != ".." }
        val candidate = segments.lastOrNull().orEmpty()
            .replace(forbiddenCharsRegex, "_")
            .replace(whitespaceRegex, " ")
            .trim()
            .trimStart('.', ' ')
            .trimEnd('.', ' ')

        if (candidate.isEmpty() || candidate == "." || candidate == "..") {
            return "attachment${extensionForMime(fallbackMimeType)}"
        }
        if (candidate.length <= MAX_FILENAME_CHARS) {
            return candidate
        }
        val dotIndex = candidate.lastIndexOf('.')
        if (dotIndex > 0 && dotIndex < candidate.length - 1) {
            val ext = candidate.substring(dotIndex + 1)
            if (safeExtRegex.matches(ext)) {
                val maxStem = (MAX_FILENAME_CHARS - ext.length - 1).coerceAtLeast(1)
                val stem = candidate.substring(0, dotIndex).take(maxStem).trimEnd('.', ' ')
                if (stem.isNotEmpty()) {
                    return "$stem.$ext"
                }
            }
        }
        return candidate.take(MAX_FILENAME_CHARS).trimEnd('.', ' ').ifEmpty {
            "attachment${extensionForMime(fallbackMimeType)}"
        }
    }

    fun sanitizeMimeType(rawMime: String?): String {
        val normalized = rawMime.orEmpty()
            .substringBefore(';')
            .trim()
            .lowercase(Locale.ROOT)
        return if (safeMimeRegex.matches(normalized)) normalized else "application/octet-stream"
    }

    fun decodeAttachmentBytes(
        dataBase64: String?,
        maxBytes: Int = MAX_ATTACHMENT_BYTES,
    ): ByteArray? {
        if (dataBase64.isNullOrBlank()) return null
        if (dataBase64.length > MAX_ATTACHMENT_BASE64_CHARS) return null
        val compact = buildString(dataBase64.length) {
            for (ch in dataBase64) {
                if (!ch.isWhitespace()) {
                    append(
                        when (ch) {
                            '-' -> '+'
                            '_' -> '/'
                            else -> ch
                        },
                    )
                }
            }
        }
        if (compact.isEmpty() || compact.length > MAX_ATTACHMENT_BASE64_CHARS) return null
        val remainder = compact.length % 4
        if (remainder == 1) return null
        val padded = when (remainder) {
            2 -> "$compact=="
            3 -> "$compact="
            else -> compact
        }
        val decoded = try {
            Base64.getDecoder().decode(padded)
        } catch (_: IllegalArgumentException) {
            return null
        }
        if (decoded.size > maxBytes) return null
        return decoded
    }

    private fun extensionForMime(mimeType: String?): String = when (sanitizeMimeType(mimeType)) {
        "application/pdf" -> ".pdf"
        "text/plain" -> ".txt"
        "text/csv" -> ".csv"
        "text/html" -> ".html"
        "application/json" -> ".json"
        "application/zip" -> ".zip"
        "image/png" -> ".png"
        "image/jpeg" -> ".jpg"
        "image/webp" -> ".webp"
        "image/gif" -> ".gif"
        else -> ".bin"
    }
}

class MediaStoreAttachmentSink(
    context: Context,
) : InboxAttachmentSink {
    private val appContext = context.applicationContext

    override suspend fun saveToDownloads(
        fileName: String,
        mimeType: String,
        bytes: ByteArray,
    ): AttachmentSaveResult {
        if (bytes.size > MAX_ATTACHMENT_BYTES) {
            return AttachmentSaveResult.Failed("Attachment exceeds 5 MB limit")
        }
        return withContext(Dispatchers.IO) {
            val resolver = appContext.contentResolver
            val safeName = InboxAttachmentUtils.sanitizeAttachmentFileName(fileName, mimeType)
            val safeMime = InboxAttachmentUtils.sanitizeMimeType(mimeType)
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, safeName)
                put(MediaStore.MediaColumns.MIME_TYPE, safeMime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri: Uri = try {
                resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                null
            } ?: return@withContext AttachmentSaveResult.Failed("Could not create file in Downloads")

            try {
                val stream = resolver.openOutputStream(uri)
                    ?: throw IllegalStateException("Unable to open Downloads output stream")
                stream.use { out ->
                    out.write(bytes)
                    out.flush()
                }
                val finalizeValues = ContentValues().apply {
                    put(MediaStore.MediaColumns.IS_PENDING, 0)
                }
                ensureActive()
                check(resolver.update(uri, finalizeValues, null, null) == 1)
                val finalName = queryDisplayName(uri) ?: safeName
                AttachmentSaveResult.Saved(finalName)
            } catch (ce: CancellationException) {
                deleteQuietly(uri)
                throw ce
            } catch (_: Throwable) {
                deleteQuietly(uri)
                AttachmentSaveResult.Failed("Could not save attachment to Downloads")
            }
        }
    }

    private fun queryDisplayName(uri: Uri): String? {
        return try {
            appContext.contentResolver.query(
                uri,
                arrayOf(MediaStore.MediaColumns.DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) {
                    cursor.getString(0)?.takeIf { it.isNotBlank() }
                } else {
                    null
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }
    }

    private fun deleteQuietly(uri: Uri) {
        try {
            appContext.contentResolver.delete(uri, null, null)
        } catch (_: Throwable) {
        }
    }
}
