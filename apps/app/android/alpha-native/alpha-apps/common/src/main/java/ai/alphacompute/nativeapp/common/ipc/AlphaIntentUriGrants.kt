package ai.alphacompute.nativeapp.common.ipc

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File
import java.util.UUID
import androidx.activity.result.contract.ActivityResultContracts

enum class UriGrantMode {
    READ,
    READ_WRITE,
}

object AlphaIntentUriGrants {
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

    // spec/app/assistant/attachments.md, "Story: Choose files to attach"
    class CameraCapture(private val context: Context, private val directory: String) {
        private var pending: UUID? = null

        fun save(state: android.os.Bundle) {
            pending?.let { state.putString("pendingCapture", it.toString()) }
        }

        fun restore(state: android.os.Bundle?) {
            pending = state?.getString("pendingCapture")?.let { runCatching { UUID.fromString(it) }.getOrNull() }
        }

        private fun file(id: UUID) = File(File(context.cacheDir, directory), "capture_$id.jpg")

        private fun uri(file: File) =
            FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)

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
            if (saved && capture.isFile && capture.length() > 0L) {
                runCatching { uri(capture) }.getOrNull()?.let { return it to capture }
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
