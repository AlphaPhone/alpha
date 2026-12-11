package ai.alphacompute.nativeapp.common.ipc

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.result.contract.ActivityResultContracts

enum class UriGrantMode {
    READ,
    READ_WRITE,
}

data class ExplicitUriGrantPlan(
    val flags: Int,
    val clipUris: List<String>,
) {
    val isActive: Boolean
        get() = flags != 0 && clipUris.isNotEmpty()
}

object AlphaIntentUriGrants {
    const val FLAG_READ: Int = Intent.FLAG_GRANT_READ_URI_PERMISSION
    const val FLAG_READ_WRITE: Int =
        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

    fun grantFlagsFor(mode: UriGrantMode): Int = when (mode) {
        UriGrantMode.READ -> FLAG_READ
        UriGrantMode.READ_WRITE -> FLAG_READ_WRITE
    }

    fun planFor(uris: List<String>, mode: UriGrantMode): ExplicitUriGrantPlan {
        val cleaned = uris.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (cleaned.isEmpty()) {
            return ExplicitUriGrantPlan(flags = 0, clipUris = emptyList())
        }
        return ExplicitUriGrantPlan(
            flags = grantFlagsFor(mode),
            clipUris = cleaned,
        )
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

    class ExplicitGrantTakePicture : ActivityResultContracts.TakePicture() {
        override fun createIntent(context: Context, input: Uri): Intent {
            val intent = super.createIntent(context, input)
            return attachReadWriteUri(intent, input)
        }
    }
}
