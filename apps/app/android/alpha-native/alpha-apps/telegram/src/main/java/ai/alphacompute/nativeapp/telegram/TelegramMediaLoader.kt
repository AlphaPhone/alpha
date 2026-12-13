package ai.alphacompute.nativeapp.telegram

import ai.alphacompute.nativeapp.chatkit.CancellationSafeImageCache
import ai.alphacompute.nativeapp.chatkit.decodeBoundedImageBitmap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class TelegramMediaLoader<T : Any>(
    private val fetchPhotoBytes: suspend (chat: String, revision: String) -> ByteArray?,
    private val fetchMediaBytes: suspend (chat: String, messageId: Long, mediaId: String) -> ByteArray?,
    private val decodePhoto: (ByteArray) -> T?,
    private val decodeMedia: (ByteArray) -> T?,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    maxPhotos: Int = DEFAULT_PHOTO_CACHE_ENTRIES,
    maxMedia: Int = DEFAULT_MEDIA_CACHE_ENTRIES,
) {
    private val photoCache = CancellationSafeImageCache<T>(maxEntries = maxPhotos)
    private val mediaCache = CancellationSafeImageCache<T>(maxEntries = maxMedia, maxBytes = 16L * 1024 * 1024)

    fun photoCacheKey(peer: String, revision: String): String = "${peer.trim()}:${revision.trim()}"

    fun mediaCacheKey(chat: String, messageId: Long, mediaId: String): String =
        "${chat.trim()}:$messageId:${mediaId.trim()}"

    fun peekPhoto(peer: String?, revision: String?): T? {
        val p = peer?.trim().orEmpty()
        val r = revision?.trim().orEmpty()
        if (p.isEmpty() || r.isEmpty()) return null
        return photoCache.peek(photoCacheKey(p, r))
    }

    suspend fun loadPhoto(peer: String?, revision: String?): T? {
        val p = peer?.trim().orEmpty()
        val r = revision?.trim().orEmpty()
        if (p.isEmpty() || r.isEmpty()) return null
        val key = photoCacheKey(p, r)
        return photoCache.getOrLoad(key, rememberMiss = false) {
            try {
                val bytes = fetchPhotoBytes(p, r) ?: return@getOrLoad null
                withContext(ioDispatcher) {
                    decodePhoto(bytes)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            }
        }
    }

    fun peekMedia(chat: String?, messageId: Long, mediaId: String?): T? {
        val c = chat?.trim().orEmpty()
        val m = mediaId?.trim().orEmpty()
        if (c.isEmpty() || messageId <= 0L || m.isEmpty()) return null
        return mediaCache.peek(mediaCacheKey(c, messageId, m))
    }

    fun isMediaKnownMiss(chat: String?, messageId: Long, mediaId: String?): Boolean {
        val c = chat?.trim().orEmpty()
        val m = mediaId?.trim().orEmpty()
        if (c.isEmpty() || messageId <= 0L || m.isEmpty()) return false
        return mediaCache.isKnownMiss(mediaCacheKey(c, messageId, m))
    }

    suspend fun loadMedia(chat: String?, messageId: Long, mediaId: String?): T? {
        val c = chat?.trim().orEmpty()
        val m = mediaId?.trim().orEmpty()
        if (c.isEmpty() || messageId <= 0L || m.isEmpty()) return null
        if (c == TELEGRAM_SERVICE_ACCOUNT) return null
        val key = mediaCacheKey(c, messageId, m)
        return mediaCache.getOrLoad(key) {
            try {
                val bytes = fetchMediaBytes(c, messageId, m) ?: return@getOrLoad null
                withContext(ioDispatcher) {
                    decodeMedia(bytes)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            }
        }
    }

    fun clearAll() {
        photoCache.clear()
        mediaCache.clear()
    }

    companion object {
        private const val DEFAULT_PHOTO_CACHE_ENTRIES = 192
        private const val DEFAULT_MEDIA_CACHE_ENTRIES = 64
        private const val AVATAR_MAX_DIMENSION_PX = 192
        private const val MEDIA_MAX_DIMENSION_PX = 1_080
        private const val TELEGRAM_SERVICE_ACCOUNT = "user:777000"

        fun createBitmapLoader(api: TelegramApiClient): TelegramMediaLoader<ImageBitmap> =
            TelegramMediaLoader(
                fetchPhotoBytes = api::fetchChatPhotoBytes,
                fetchMediaBytes = api::fetchMessageMediaBytes,
                decodePhoto = { bytes -> decodeBoundedImageBitmap(bytes, maxDimensionPx = AVATAR_MAX_DIMENSION_PX) },
                decodeMedia = { bytes -> decodeBoundedImageBitmap(bytes, maxDimensionPx = MEDIA_MAX_DIMENSION_PX, preserveAlpha = false) },
            )
    }
}

internal fun TelegramUiState.chatPhotoVersion(peer: String, row: TelegramChat?, hit: TelegramMessage? = null): String? {
    if (status?.user?.peerKey == peer) return null
    val primary = row?.takeIf { it.chat == peer }?.photoVersion
    if (!primary.isNullOrBlank()) return primary
    val query = searchQuery.trim()
    if (query.isNotEmpty()) {
        val matches = searchResults?.takeIf { it.query == query }?.chats.orEmpty()
        (contactMatches.asSequence() + matches.asSequence())
            .firstOrNull { it.chat == peer && !it.photoVersion.isNullOrBlank() }?.photoVersion?.let { return it }
    }
    return hit?.takeIf { !it.out && it.chat == peer && it.from == peer }?.fromPhotoVersion
}

@Composable
internal fun rememberTelegramAvatar(
    mediaLoader: TelegramMediaLoader<ImageBitmap>?,
    peer: String?,
    photoVersion: String?,
): ImageBitmap? {
    val cleanPeer = peer?.trim().orEmpty()
    val cleanRev = photoVersion?.trim().orEmpty()
    var bitmap by remember(mediaLoader, cleanPeer, cleanRev) {
        mutableStateOf(mediaLoader?.peekPhoto(cleanPeer, cleanRev))
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(mediaLoader, cleanPeer, cleanRev, lifecycle) {
        if (mediaLoader == null || cleanPeer.isEmpty() || cleanRev.isEmpty()) {
            bitmap = null
            return@LaunchedEffect
        }
        val cached = mediaLoader.peekPhoto(cleanPeer, cleanRev)
        if (cached != null) {
            bitmap = cached
            return@LaunchedEffect
        }
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            bitmap = mediaLoader.loadPhoto(cleanPeer, cleanRev)
        }
    }
    return bitmap
}

@Composable
internal fun rememberTelegramInlineImage(
    mediaLoader: TelegramMediaLoader<ImageBitmap>?,
    chat: String,
    messageId: Long,
    media: TelegramMessageMedia?,
): Pair<ImageBitmap?, Boolean> {
    val eligible = mediaLoader != null && media != null && media.isInlineImage
    val mediaId = media?.id.orEmpty()
    var bitmap by remember(mediaLoader, chat, messageId, mediaId, eligible) {
        mutableStateOf(if (eligible) mediaLoader?.peekMedia(chat, messageId, mediaId) else null)
    }
    var loading by remember(mediaLoader, chat, messageId, mediaId, eligible) {
        mutableStateOf(
            eligible &&
                mediaLoader?.peekMedia(chat, messageId, mediaId) == null &&
                mediaLoader?.isMediaKnownMiss(chat, messageId, mediaId) != true,
        )
    }
    LaunchedEffect(mediaLoader, chat, messageId, mediaId, eligible) {
        val loader = mediaLoader
        if (loader == null || !eligible) {
            bitmap = null
            loading = false
            return@LaunchedEffect
        }
        val cached = loader.peekMedia(chat, messageId, mediaId)
        if (cached != null) {
            bitmap = cached
            loading = false
            return@LaunchedEffect
        }
        loading = true
        try {
            bitmap = loader.loadMedia(chat, messageId, mediaId)
        } finally {
            loading = false
        }
    }
    return bitmap to loading
}
