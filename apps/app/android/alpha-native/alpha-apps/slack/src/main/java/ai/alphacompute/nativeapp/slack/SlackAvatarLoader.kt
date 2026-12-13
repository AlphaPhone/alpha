package ai.alphacompute.nativeapp.slack

import ai.alphacompute.nativeapp.chatkit.CancellationSafeImageCache
import ai.alphacompute.nativeapp.chatkit.SafeHttpsImageFetcher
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

object SlackAvatarResolver {
    fun safeAvatarUrl(rawUrl: String?): String? {
        val trimmed = rawUrl?.trim().orEmpty()
        return trimmed.takeIf { SafeHttpsImageFetcher.isSafeHttpsImageUrl(it) }
    }

    fun forUser(user: SlackUser?): String? = safeAvatarUrl(user?.image)

    fun forMessage(message: SlackMessage, directory: Map<String, SlackUser>): String? =
        safeAvatarUrl(message.userImage) ?: forUser(directory[message.user])

    fun forConversation(conversation: SlackConversation, directory: Map<String, SlackUser>): String? =
        safeAvatarUrl(conversation.peerImage) ?: conversation.peer?.let { forUser(directory[it]) }
}

class SlackAvatarLoader<T : Any>(
    private val fetchBytes: suspend (httpsUrl: String) -> ByteArray?,
    private val decode: (ByteArray) -> T?,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    maxEntries: Int = DEFAULT_CACHE_ENTRIES,
) {
    private val cache = CancellationSafeImageCache<T>(maxEntries = maxEntries)

    fun peek(rawUrl: String?): T? {
        val safeUrl = SlackAvatarResolver.safeAvatarUrl(rawUrl) ?: return null
        return cache.peek(safeUrl)
    }

    suspend fun load(rawUrl: String?): T? {
        val safeUrl = SlackAvatarResolver.safeAvatarUrl(rawUrl) ?: return null
        return cache.getOrLoad(safeUrl, rememberMiss = false) {
            try {
                withContext(ioDispatcher) {
                    val bytes = fetchBytes(safeUrl) ?: return@withContext null
                    decode(bytes)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            }
        }
    }

    fun clear() {
        cache.clear()
    }

    companion object {
        private const val DEFAULT_CACHE_ENTRIES = 192
        private const val AVATAR_MAX_DIMENSION_PX = 192
        private const val AVATAR_MIN_DIMENSION_PX = 16

        fun createBitmapLoader(
            fetcher: SafeHttpsImageFetcher = SafeHttpsImageFetcher(),
        ): SlackAvatarLoader<ImageBitmap> = SlackAvatarLoader(
            fetchBytes = { url -> fetcher.fetch(url) },
            decode = { bytes ->
                decodeBoundedImageBitmap(
                    bytes = bytes,
                    maxDimensionPx = AVATAR_MAX_DIMENSION_PX,
                    minDimensionPx = AVATAR_MIN_DIMENSION_PX,
                )
            },
        )
    }
}

@Composable
internal fun rememberSlackAvatar(
    avatarLoader: SlackAvatarLoader<ImageBitmap>?,
    rawUrl: String?,
): ImageBitmap? {
    val safeUrl = remember(rawUrl) { SlackAvatarResolver.safeAvatarUrl(rawUrl) }
    var bitmap by remember(avatarLoader, safeUrl) {
        mutableStateOf(if (safeUrl != null) avatarLoader?.peek(safeUrl) else null)
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(avatarLoader, safeUrl, lifecycle) {
        if (avatarLoader == null || safeUrl == null) {
            bitmap = null
            return@LaunchedEffect
        }
        val cached = avatarLoader.peek(safeUrl)
        if (cached != null) {
            bitmap = cached
            return@LaunchedEffect
        }
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            bitmap = avatarLoader.load(safeUrl)
        }
    }
    return bitmap
}
