package ai.alphacompute.nativeapp.common.ipc

import android.content.ClipData
import android.content.ComponentName
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Process
import android.os.SystemClock
import android.provider.MediaStore
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import androidx.core.content.IntentCompat
import java.io.File
import java.util.UUID
import java.util.concurrent.Semaphore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull

enum class UriGrantMode {
    READ,
    READ_WRITE,
}

object AlphaIntentUriGrants {
    const val MAX_SHARE_URIS = 10
    const val FLAG_READ: Int = Intent.FLAG_GRANT_READ_URI_PERMISSION
    const val FLAG_READ_WRITE: Int =
        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

    fun grantFlagsFor(mode: UriGrantMode): Int = when (mode) {
        UriGrantMode.READ -> FLAG_READ
        UriGrantMode.READ_WRITE -> FLAG_READ_WRITE
    }

    fun attachReadUri(intent: Intent, uri: Uri, label: CharSequence = ""): Intent {
        return attachUris(intent, listOf(uri), UriGrantMode.READ, label)
    }

    fun attachReadUris(intent: Intent, uris: List<Uri>, label: CharSequence = ""): Intent {
        return attachUris(intent, uris, UriGrantMode.READ, label)
    }

    fun attachReadWriteUri(intent: Intent, uri: Uri, label: CharSequence = ""): Intent {
        return attachUris(intent, listOf(uri), UriGrantMode.READ_WRITE, label)
    }

    fun attachUris(
        intent: Intent,
        uris: List<Uri>,
        mode: UriGrantMode,
        label: CharSequence = "",
    ): Intent {
        if (uris.isEmpty()) return intent
        intent.addFlags(grantFlagsFor(mode))
        val existing = intent.clipData
        val clip = if (existing != null) {
            for (uri in uris) {
                existing.addItem(ClipData.Item(uri))
            }
            existing
        } else {
            val created = ClipData.newRawUri(label, uris.first())
            for (idx in 1 until uris.size) {
                created.addItem(ClipData.Item(uris[idx]))
            }
            created
        }
        intent.clipData = clip
        return intent
    }

    fun buildShareSingleIntent(
        uri: Uri,
        mimeType: String,
        label: CharSequence = "",
    ): Intent {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType.ifBlank { "*/*" }
            putExtra(Intent.EXTRA_STREAM, uri)
        }
        return attachReadUri(intent, uri, label)
    }

    fun buildShareMultipleIntent(uris: List<Uri>, mimeType: String, label: String): Intent {
        require(uris.size in 1..MAX_SHARE_URIS)
        val streams = ArrayList(uris)
        require(streams.distinct().size == streams.size)
        require(streams.all {
            it.scheme == ContentResolver.SCHEME_CONTENT && !it.authority.isNullOrBlank() && it.pathSegments.isNotEmpty()
        })
        val intent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = mimeType.ifBlank { "*/*" }
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, streams)
        }
        return attachReadUris(intent, streams, label)
    }

    fun buildViewUriIntent(
        uri: Uri,
        mimeType: String,
        targetPackage: String? = null,
        label: CharSequence = "",
    ): Intent {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            if (!targetPackage.isNullOrBlank()) {
                setPackage(targetPackage)
            }
            setDataAndType(uri, mimeType.ifBlank { "*/*" })
        }
        return attachReadUri(intent, uri, label)
    }

    fun buildResultUriIntent(
        uri: Uri,
        label: CharSequence = "",
    ): Intent {
        val intent = Intent().apply {
            data = uri
        }
        return attachReadUri(intent, uri, label)
    }

    fun isChatSource(source: String?): Boolean = when (source?.trim()) {
        "ai.alphacompute.os.overlay", "ai.alphacompute.native.assistant" -> true
        else -> false
    }

    fun isSavedScreenshot(packageName: String, intent: Intent) =
        intent.component == ComponentName(packageName, "$packageName.AlphaSavedScreenshot")

    fun canReadSharedMedia(context: Context, intent: Intent, attachments: List<String>): Boolean =
        attachments.all { raw ->
            val uri = Uri.parse(raw)
            if (uri.authority?.substringAfterLast('@') != MediaStore.AUTHORITY) return@all true
            val clip = intent.clipData
            intent.flags and FLAG_READ != 0 && intent.flags and Intent.FLAG_GRANT_PREFIX_URI_PERMISSION == 0 &&
                (uri == intent.data || clip != null && (0 until clip.itemCount).any { clip.getItemAt(it).uri == uri }) &&
                hasMediaGrant(context, uri)
        }

    private fun hasMediaGrant(context: Context, uri: Uri): Boolean =
        uri.scheme == ContentResolver.SCHEME_CONTENT && uri.authority == MediaStore.AUTHORITY && uri.pathSegments.isNotEmpty() &&
            runCatching {
                context.checkUriPermission(uri, Process.myPid(), Process.myUid(), FLAG_READ) == PackageManager.PERMISSION_GRANTED
            }.getOrDefault(false)

    // spec/app/assistant/attachments.md, "Story: Choose files to attach"
    class SavedScreenshots(private val capacity: Int) {
        private val images = LinkedHashSet<Uri>()
        private var session: ResidentSession? = null
        private var startup: ResidentSessions.FirstOwner? = null
        private var startedAt = 0L
        private var reading: CompletableDeferred<*>? = null

        val pending get() = images.isNotEmpty()

        fun offer(
            context: Context,
            intent: Intent,
            owner: ResidentSession?,
            firstOwner: ResidentSessions.FirstOwner?,
            attached: List<String?>,
            now: Long,
        ): Boolean {
            val source = intent.getStringExtra(AlphaBinderContract.EXTRA_SCREENSHOT_SOURCE_PACKAGE)
            val grantFlags = FLAG_READ_WRITE or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
            if (!isSavedScreenshot(context.packageName, intent) || intent.action != AlphaBinderContract.ACTION_ADD_SCREENSHOT_TO_CHAT ||
                intent.type != "image/png" || intent.flags and grantFlags != FLAG_READ ||
                intent.hasExtra(Intent.EXTRA_TEXT) || source.isNullOrBlank() || isChatSource(source) ||
                isChatSource(intent.getStringExtra("alpha.screenshot.sourcePackage")) ||
                isChatSource(intent.getStringExtra(AlphaBinderContract.EXTRA_ASSIST_PACKAGE))
            ) return false
            val uri = intent.data ?: return false
            val clip = intent.clipData ?: return false
            if (clip.itemCount != 1 || clip.getItemAt(0).uri != uri ||
                IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java) != uri ||
                !hasMediaGrant(context, uri)
            ) return false
            if (pending && owner !== session) return false
            if (!pending && owner == null && firstOwner?.retired != false) return false
            if (uri in images || uri.toString() in attached) return true
            if (images.size + attached.size >= capacity) return false
            if (!pending) {
                session = owner
                startup = firstOwner.takeIf { owner == null }
                startedAt = now
            }
            images += uri
            return true
        }

        fun expire(now: Long): Boolean {
            val waiting = startup ?: return false
            if (!waiting.retired && now - startedAt in 0L until OWNER_WAIT_MS) return false
            clear()
            return true
        }

        suspend fun awaitExpiry(): Boolean {
            val waiting = startup ?: return false
            withTimeoutOrNull(OWNER_WAIT_MS) { waiting.awaitRetirement() }
            return startup === waiting && expire(SystemClock.elapsedRealtime())
        }

        suspend fun <T : Any> readNext(
            scope: CoroutineScope,
            context: Context,
            owner: ResidentSession,
            decode: (Uri) -> T?,
        ): T? {
            val started = SystemClock.elapsedRealtime()
            val uri = next(context, owner, started) ?: return null
            val attempt = CompletableDeferred<T?>()
            reading = attempt
            val worker = scope.launch(Dispatchers.IO) {
                try {
                    attempt.complete(runInterruptible {
                        if (!readers.tryAcquire()) return@runInterruptible null
                        try {
                            decode(uri)
                        } finally {
                            readers.release()
                        }
                    })
                } catch (cancelled: CancellationException) {
                    attempt.cancel(cancelled)
                } catch (_: Exception) {
                    attempt.complete(null)
                }
            }
            val value = try {
                withTimeoutOrNull(READ_TIMEOUT_MS) { attempt.await() }
            } finally {
                worker.cancel()
                attempt.cancel()
            }
            if (reading !== attempt) return null
            reading = null
            if (!finish(uri, owner) || SystemClock.elapsedRealtime() - started !in 0L until READ_TIMEOUT_MS ||
                !hasMediaGrant(context, uri)
            ) return null
            return value
        }

        internal fun next(context: Context, owner: ResidentSession, now: Long): Uri? {
            if (!pending || expire(now)) return null
            if (startup?.admits(owner) == true) {
                session = owner
                startup = null
            }
            if (session !== owner) {
                clear()
                return null
            }
            val uri = images.first()
            if (hasMediaGrant(context, uri)) return uri
            finish(uri, owner)
            return null
        }

        internal fun finish(uri: Uri, owner: ResidentSession?): Boolean {
            if (owner == null || owner !== session || images.firstOrNull() !== uri) return false
            images.remove(uri)
            if (!pending) clear()
            return true
        }

        fun clear() {
            val retired = reading
            reading = null
            images.clear()
            session = null
            startup = null
            retired?.cancel()
        }

        companion object {
            const val OWNER_WAIT_MS = 20_000L
            internal const val READ_TIMEOUT_MS = 8_000L
            private val readers = Semaphore(2)
        }
    }

    // spec/app/assistant/attachments.md, "Story: Choose files to attach"
    class PendingPicker {
        val pending: Boolean get() = scope != null
        private var scope: String? = null
        private var epoch: Long = 0
        private var deferred: (() -> Unit)? = null

        fun begin(owner: ResidentSession?) {
            scope = owner?.ownerScope
            epoch = owner?.epoch ?: 0
            deferred = null
        }

        fun save(state: android.os.Bundle) {
            if (scope == null) return
            state.putString("pickerOwner", scope)
            state.putLong("pickerEpoch", epoch)
        }

        fun restore(state: android.os.Bundle?) {
            scope = state?.getString("pickerOwner")
            epoch = state?.getLong("pickerEpoch") ?: 0
        }

        fun deliver(owner: ResidentSession?, accept: () -> Unit) {
            if (scope == null || deferred != null) return
            deferred = accept
            if (owner != null) ownerChanged(owner)
        }

        fun ownerChanged(owner: ResidentSession?): Boolean {
            if (scope == null) return true
            if (owner == null || owner.ownerScope != scope || owner.epoch != epoch) {
                begin(null)
                return false
            }
            val accept = deferred ?: return true
            begin(null)
            accept()
            return true
        }
    }

    class CameraCapture(
        private val context: Context,
        private val directory: String,
        private val authority: String? = null,
    ) {
        private var pending: UUID? = null

        fun save(state: android.os.Bundle) {
            pending?.let { state.putString("pendingCapture", it.toString()) }
        }

        fun restore(state: android.os.Bundle?) {
            pending = state?.getString("pendingCapture")?.let { runCatching { UUID.fromString(it) }.getOrNull() }
        }

        private fun file(id: UUID) = File(File(context.cacheDir, directory), "capture_$id.jpg")

        private fun uri(file: File) =
            FileProvider.getUriForFile(context, authority ?: context.packageName + ".fileprovider", file)

        fun launch(open: (Uri) -> Unit): Boolean {
            if (pending != null) return false
            val id = UUID.randomUUID()
            val target = file(id)
            target.parentFile?.mkdirs()
            pending = id
            return try {
                open(uri(target))
                true
            } catch (_: RuntimeException) {
                finish(false)
                false
            }
        }

        fun finish(saved: Boolean): Pair<Uri, File>? {
            val capture = pending?.let(::file) ?: return null
            pending = null
            val target = runCatching { uri(capture) }.getOrNull()
            if (target != null) {
                runCatching { context.revokeUriPermission(target, FLAG_READ_WRITE) }
                if (saved && capture.isFile && capture.length() > 0L) return target to capture
            }
            capture.delete()
            return null
        }
    }

    class ExplicitGrantTakePicture : ActivityResultContracts.TakePicture() {
        override fun createIntent(context: Context, input: Uri): Intent {
            val intent = super.createIntent(context, input)
            return attachReadWriteUri(intent, input)
        }
    }
}
