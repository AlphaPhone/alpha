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
    """(?i)(?:(?:aci|pni|uuid):\s*)?[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}""",
)
private val e164 = Regex("""[+][1-9][0-9]{6,14}""")

internal fun signalPersonLabel(text: String, fallback: String = "Signal contact"): String =
    text.trim().takeUnless { it.isBlank() || serviceId.matches(it) } ?: fallback

private fun directAci(raw: String?): String? = raw?.trim()?.lowercase()?.removePrefix("aci:")?.takeIf {
    it.length == 36 && serviceId.matches(it) && it != "00000000-0000-0000-0000-000000000000"
}

internal fun SignalUiState.groupSenderLabel(message: SignalMessage): String {
    val fallback = signalPersonLabel(message.senderName)
    if (!listCurrent || !isLinked || checkingIdentity || linkingBusy || unreachable || notOffered ||
        loadingChats || loadingStatus || status?.aci.isNullOrBlank() || (status?.deviceId ?: 0) <= 0 ||
        activeChatId != message.chatId || loadedHistoryChatId != message.chatId ||
        !message.direction.equals("inbound", ignoreCase = true) || message.isDeleted ||
        chats.none { it.id == message.chatId && it.isGroup && it.isMember && it.accepted }
    ) return fallback
    val sender = directAci(message.senderId) ?: return fallback
    val peer = chats.singleOrNull { directAci(it.id) == sender || directAci(it.aci) == sender } ?: return fallback
    if (!peer.nativeUniqueDirectName || !peer.accepted || peer.archived || peer.type != "direct" ||
        peer.safetyState.equals("Changed", ignoreCase = true) || peer.containsCredentials ||
        directAci(peer.id) != sender || (peer.aci != null && directAci(peer.aci) != sender)
    ) return fallback
    val label = message.senderName.trim()
    if (label.isNotBlank() && directAci(label) != sender && !(e164.matches(label) && label == peer.number)) return fallback
    return peer.title.takeUnless { it.length > 128 || it.any(Char::isISOControl) || e164.matches(it) }
        ?.let { signalPersonLabel(it, fallback) } ?: fallback
}

// Do not derive a lookup key from the display name, partial digits or an account identifier.
internal fun SignalChat.contactNumber(): String? {
    if (isGroup || isNoteToSelf) return null
    val value = number?.trim()?.takeIf { it.isNotEmpty() } ?: id
    return value.takeIf { e164.matches(it) && (!e164.matches(id) || it == id) }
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

internal fun exactSignalContactId(number: String, rows: List<SignalNameCandidate>): Long? {
    if (!e164.matches(number) || rows.isEmpty() || rows.any { it.contactId <= 0 || it.number != number }) return null
    if (rows.any { it.contactId != rows.first().contactId }) return null
    return rows.first().contactId
}

internal fun exactSignalName(number: String, rows: List<SignalNameCandidate>): String? {
    if (exactSignalContactId(number, rows) == null) return null
    val name = rows.map { it.name?.trim() }.distinct().singleOrNull() ?: return null
    return name.takeUnless { it.isBlank() || it.length > 128 || it.any(Char::isISOControl) ||
        serviceId.matches(it) || e164.matches(it) }
}

private fun Context.canReadSignalNames() =
    checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

private fun readSignalContact(context: Context, number: String): SignalNameCandidate? {
    if (!context.canReadSignalNames()) return null
    val projection = arrayOf(Phone.CONTACT_ID, Phone.NORMALIZED_NUMBER, Phone.DISPLAY_NAME_PRIMARY)
    return try {
        context.contentResolver.query(Phone.CONTENT_URI, projection, "${Phone.NORMALIZED_NUMBER} = ?", arrayOf(number), null)
            ?.use { cursor ->
                if (cursor.count !in 1..32) return@use null
                val rows = mutableListOf<SignalNameCandidate>()
                while (cursor.moveToNext()) rows.add(SignalNameCandidate(cursor.getLong(0), cursor.getString(1), cursor.getString(2)))
                val id = exactSignalContactId(number, rows) ?: return@use null
                SignalNameCandidate(id, number, exactSignalName(number, rows))
            }
    } catch (_: RuntimeException) {
        null
    }
}

private val nameReads = Dispatchers.IO.limitedParallelism(2)

@Composable
internal fun rememberSignalContact(chat: SignalChat, loader: AlphaContactPhotoLoader?): SignalNameCandidate? {
    val number = chat.contactNumber() ?: return null
    if (loader == null) return null
    val context = LocalContext.current.applicationContext
    if (!context.canReadSignalNames()) return null
    val epoch = loader.cacheEpoch.collectAsState().value
    var contact by remember(loader, epoch, chat.id, number) { mutableStateOf<SignalNameCandidate?>(null) }
    LaunchedEffect(loader, epoch, chat.id, number) {
        val found = withContext(nameReads) { readSignalContact(context, number) }
        if (loader.cacheEpoch.value == epoch && context.canReadSignalNames()) contact = found
    }
    return contact
}

internal data class SignalPattern(val color: Int, val cells: Int, val description: String)

internal fun SignalChat.signalPattern(owner: String?): SignalPattern? {
    if (owner.isNullOrBlank() || isGroup || isNoteToSelf || contactNumber() != null) return null
    if (title.isNotBlank() && !serviceId.matches(title.trim())) return null
    val peer = (aci ?: id).takeIf { serviceId.matches(it) } ?: return null
    val key = owner.lowercase().removePrefix("aci:") + "/" + peer.lowercase().removePrefix("aci:")
    val bytes = java.security.MessageDigest.getInstance("SHA-256").digest(key.toByteArray())
    val tone = when ((bytes[0].toInt() and 255) % 6) {
        0 -> 0xff4462a3 to "Blue"
        1 -> 0xff347876 to "Teal"
        2 -> 0xff7864a7 to "Purple"
        3 -> 0xff99526e to "Rose"
        4 -> 0xff8e623a to "Amber"
        else -> 0xff4b7351 to "Green"
    }
    val cells = ((bytes[1].toInt() and 127) shl 8) or (bytes[2].toInt() and 255) or 128
    return SignalPattern(tone.first.toInt(), cells, tone.second + " patterned placeholder")
}
