package ai.alphacompute.nativeapp.signal

import ai.alphacompute.nativeapp.common.ui.AlphaContactPhotoLoader
import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract.CommonDataKinds.Phone
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val serviceId = Regex(
    """(?i)(?:(?:aci|pni|uuid):)?[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}""",
)
private val e164 = Regex("""[+][1-9][0-9]{6,14}""")

internal fun signalPersonLabel(text: String, fallback: String = "Signal contact"): String =
    text.trim().takeUnless { it.isBlank() || serviceId.matches(it) } ?: fallback

// Do not derive a lookup key from the display name, partial digits or an account identifier.
internal fun SignalChat.contactNumber(): String? {
    if (isGroup || isNoteToSelf) return null
    val value = number?.trim()?.takeIf { it.isNotEmpty() } ?: id
    return value.takeIf { e164.matches(it) }
}

internal fun SignalChat.safeLabel(): String {
    if (isGroup) return signalTitle(id, title)
    if (isNoteToSelf) return "Note to Self"
    return signalPersonLabel(title, contactNumber() ?: "Signal contact")
}

internal fun SignalChat.nameLookupNumber(): String? {
    val phone = contactNumber() ?: return null
    return phone.takeIf { title.isBlank() || title.trim() == phone || serviceId.matches(title.trim()) }
}

internal data class SignalNameCandidate(val contactId: Long, val number: String?, val name: String?)

internal fun exactSignalName(number: String, rows: List<SignalNameCandidate>): String? {
    if (!e164.matches(number) || rows.isEmpty() || rows.any { it.contactId <= 0 || it.number != number }) return null
    if (rows.any { it.contactId != rows.first().contactId }) return null
    val name = rows.map { it.name?.trim() }.distinct().singleOrNull() ?: return null
    return name.takeUnless { it.isBlank() || it.length > 128 || it.any(Char::isISOControl) ||
        serviceId.matches(it) || e164.matches(it) }
}

private fun Context.canReadSignalNames() =
    checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

private fun readSignalName(context: Context, number: String): String? {
    if (!context.canReadSignalNames()) return null
    val projection = arrayOf(Phone.CONTACT_ID, Phone.NORMALIZED_NUMBER, Phone.DISPLAY_NAME_PRIMARY)
    return try {
        context.contentResolver.query(Phone.CONTENT_URI, projection, "${Phone.NORMALIZED_NUMBER} = ?", arrayOf(number), null)
            ?.use { cursor ->
                if (cursor.count !in 1..32) return@use null
                val rows = mutableListOf<SignalNameCandidate>()
                while (cursor.moveToNext()) rows.add(SignalNameCandidate(cursor.getLong(0), cursor.getString(1), cursor.getString(2)))
                exactSignalName(number, rows)
            }
    } catch (_: RuntimeException) {
        null
    }
}

private val nameReads = Dispatchers.IO.limitedParallelism(2)

// Address-book names remain in this composition. A new owner or a resume invalidates the loader epoch.
@Composable
internal fun rememberSignalName(chat: SignalChat, loader: AlphaContactPhotoLoader?): String {
    val fallback = chat.safeLabel()
    val number = chat.nameLookupNumber() ?: return fallback
    if (loader == null) return fallback
    val context = LocalContext.current.applicationContext
    if (!context.canReadSignalNames()) return fallback
    val epoch = loader.cacheEpoch.collectAsState().value
    var name by remember(loader, epoch, chat.id, number) { mutableStateOf<String?>(null) }
    LaunchedEffect(loader, epoch, chat.id, number) {
        val found = withContext(nameReads) { readSignalName(context, number) }
        if (loader.cacheEpoch.value == epoch && context.canReadSignalNames()) name = found
    }
    return name ?: fallback
}
