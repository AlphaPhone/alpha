package ai.alphacompute.nativeapp.phone

import ai.alphacompute.ipc.AlphaDialHandoff
import android.Manifest
import android.app.role.RoleManager
import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.ContentProviderOperation
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.CallLog
import android.provider.ContactsContract
import android.provider.VoicemailContract
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.CallEndpoint
import android.telecom.CallEndpointException
import android.os.OutcomeReceiver
import android.telecom.InCallService
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import android.telecom.VideoProfile
import android.telephony.ServiceState
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import androidx.core.os.BundleCompat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Raw cursor row projections kept framework-free so mappers are 100% JVM unit-testable.
 */
data class RawContactPhoneRow(
    val contactId: String,
    val displayName: String,
    val number: String,
    val phoneType: Int,
    val customLabel: String? = null,
    val starred: Boolean = false,
    val email: String? = null,
    val organization: String? = null,
    val photoUri: String? = null,
    val photoThumbnailUri: String? = null,
)

data class RawCallLogRow(
    val id: String,
    val cachedName: String?,
    val number: String,
    val callType: Int,
    val dateEpochMs: Long,
    val durationSec: Long,
)

data class PhonePermissionsSnapshot(
    val readContacts: Boolean = false,
    val writeContacts: Boolean = false,
    val readCallLog: Boolean = false,
    val callPhone: Boolean = false,
)

enum class CallPlaceOutcome {
    TELECOM_PLACED,
    DIALER_OPENED,
    UNKNOWN,
    FAILED,
}

internal enum class CallRoute { DIRECT, DIALER, BLOCKED }

internal fun externalDialer(self: String, system: String?, preferred: String?, emergency: Boolean): String? =
    listOfNotNull(if (emergency) null else preferred, system).firstOrNull { it.isNotBlank() && it != self }

internal fun ownerCallRoute(
    canPlace: Boolean, inCall: Boolean?, inService: Boolean?, emergency: Boolean?,
): CallRoute = when {
    inCall == true -> CallRoute.BLOCKED
    emergency == true -> CallRoute.DIALER
    inService == false -> CallRoute.BLOCKED
    canPlace && emergency == false && inService == true && inCall == false -> CallRoute.DIRECT
    else -> CallRoute.DIALER
}

/**
 * Pure-Kotlin mappers from Android `ContactsContract` & `CallLog.Calls` cursor rows into domain models.
 */
object PhoneProviderMappers {
    const val PHONE_TYPE_HOME = 1
    const val PHONE_TYPE_MOBILE = 2
    const val PHONE_TYPE_WORK = 3

    const val CALL_TYPE_INCOMING = 1
    const val CALL_TYPE_OUTGOING = 2
    const val CALL_TYPE_MISSED = 3
    const val CALL_TYPE_VOICEMAIL = 4
    const val CALL_TYPE_REJECTED = 5
    const val CALL_TYPE_BLOCKED = 6

    fun mapPhoneTypeLabel(phoneType: Int, customLabel: String?): String {
        if (!customLabel.isNullOrBlank()) return customLabel.trim()
        return when (phoneType) {
            PHONE_TYPE_HOME -> "Home"
            PHONE_TYPE_WORK -> "Work"
            PHONE_TYPE_MOBILE -> "Mobile"
            else -> "Other"
        }
    }

    fun mapContacts(rows: List<RawContactPhoneRow>): List<ContactEntry> {
        val deduped = LinkedHashMap<String, ContactEntry>()
        for (row in rows) {
            val cleanName = row.displayName.trim()
            val cleanNumber = row.number.trim()
            if (cleanName.isEmpty() && cleanNumber.isEmpty()) continue
            val key = row.contactId.ifBlank { "${cleanName.lowercase()}|${T9DialMatcher.digitsOnly(cleanNumber)}" }
            val existing = deduped[key]
            if (existing == null) {
                deduped[key] = ContactEntry(
                    id = "sys-$key",
                    name = cleanName.ifEmpty { T9DialMatcher.formatDialNumber(cleanNumber) },
                    phoneNumber = T9DialMatcher.formatDialNumber(cleanNumber),
                    phoneLabel = mapPhoneTypeLabel(row.phoneType, row.customLabel),
                    email = row.email?.trim()?.takeIf { it.isNotEmpty() },
                    role = row.organization?.trim()?.takeIf { it.isNotEmpty() },
                    isFavorite = row.starred,
                    photoUri = row.photoUri?.trim()?.takeIf { it.isNotEmpty() },
                    photoThumbnailUri = row.photoThumbnailUri?.trim()?.takeIf { it.isNotEmpty() },
                )
            } else {
                val another = ContactNumber(T9DialMatcher.formatDialNumber(cleanNumber), mapPhoneTypeLabel(row.phoneType, row.customLabel))
                val known = another.number.isEmpty() || existing.numbers.any {
                    it.number == another.number || PhoneBlockingUtils.numbersMatch(it.number, another.number)
                }
                deduped[key] = existing.copy(
                    otherNumbers = if (known) existing.otherNumbers else existing.otherNumbers + another,
                    isFavorite = existing.isFavorite || row.starred,
                    email = existing.email ?: row.email?.trim()?.takeIf { it.isNotEmpty() },
                    role = existing.role ?: row.organization?.trim()?.takeIf { it.isNotEmpty() },
                    photoUri = existing.photoUri ?: row.photoUri?.trim()?.takeIf { it.isNotEmpty() },
                    photoThumbnailUri = existing.photoThumbnailUri
                        ?: row.photoThumbnailUri?.trim()?.takeIf { it.isNotEmpty() },
                )
            }
        }
        return deduped.values.sortedBy { it.name.lowercase() }
    }

    fun mapCallDirection(callType: Int): CallDirection = when (callType) {
        CALL_TYPE_INCOMING -> CallDirection.INCOMING
        CALL_TYPE_OUTGOING -> CallDirection.OUTGOING
        CALL_TYPE_VOICEMAIL -> CallDirection.VOICEMAIL
        CALL_TYPE_MISSED -> CallDirection.MISSED
        CALL_TYPE_REJECTED -> CallDirection.REJECTED
        CALL_TYPE_BLOCKED -> CallDirection.BLOCKED
        else -> CallDirection.INCOMING
    }

    fun formatDuration(durationSec: Long): String? {
        if (durationSec <= 0L) return null
        val mins = durationSec / 60L
        val secs = durationSec % 60L
        return if (mins > 0L) "${mins}m ${secs}s" else "${secs}s"
    }

    fun mapCallLogs(
        rows: List<RawCallLogRow>,
        contacts: List<ContactEntry>,
        nowEpochMs: Long,
    ): List<CallLogEntry> {
        val contactIndex = ContactsOrganizer.contactIndex(contacts)
        val todayStart = startOfDayEpochMs(nowEpochMs)
        val yesterdayStart = startOfDayEpochMs(nowEpochMs, days = -1)
        val timeFmt = SimpleDateFormat("h:mm a", Locale.US)
        val dateFmt = SimpleDateFormat("MMM d", Locale.US)

        return rows
            .sortedByDescending { it.dateEpochMs }
            .map { row ->
                val resolved = contactIndex[PhoneBlockingUtils.normalizeDigits(row.number)]
                val formattedNumber = T9DialMatcher.formatDialNumber(row.number.trim())
                val groupLabel = when {
                    row.dateEpochMs >= todayStart -> "Today"
                    row.dateEpochMs >= yesterdayStart -> "Yesterday"
                    else -> "Earlier"
                }
                val timeLabel = when {
                    row.dateEpochMs >= todayStart -> {
                        val deltaMin = ((nowEpochMs - row.dateEpochMs) / 60_000L).coerceAtLeast(0L)
                        when {
                            deltaMin < 1L -> "Just now"
                            deltaMin < 60L -> "$deltaMin min ago"
                            else -> timeFmt.format(Date(row.dateEpochMs))
                        }
                    }
                    row.dateEpochMs >= yesterdayStart -> timeFmt.format(Date(row.dateEpochMs))
                    else -> dateFmt.format(Date(row.dateEpochMs))
                }
                CallLogEntry(
                    id = "syslog-${row.id}",
                    contactId = resolved?.id,
                    displayName = resolved?.name ?: row.cachedName?.trim()?.takeIf { it.isNotEmpty() },
                    phoneNumber = formattedNumber.ifEmpty { row.number },
                    direction = mapCallDirection(row.callType),
                    groupLabel = groupLabel,
                    timeLabel = timeLabel,
                    durationLabel = formatDuration(row.durationSec),
                )
            }
    }

    fun formatVoicemailDuration(durationSec: Long): String {
        val safeSec = durationSec.coerceAtLeast(0L)
        val mins = safeSec / 60L
        val secs = safeSec % 60L
        return String.format(Locale.US, "%d:%02d", mins, secs)
    }

    fun mapVoicemails(
        rows: List<RawVoicemailRow>,
        contacts: List<ContactEntry>,
        nowEpochMs: Long,
    ): List<VoicemailEntry> {
        val contactIndex = ContactsOrganizer.contactIndex(contacts)
        val todayStart = startOfDayEpochMs(nowEpochMs)
        val yesterdayStart = startOfDayEpochMs(nowEpochMs, days = -1)
        val timeFmt = SimpleDateFormat("h:mm a", Locale.US)
        val dateFmt = SimpleDateFormat("MMM d", Locale.US)

        return rows
            .sortedByDescending { it.dateEpochMs }
            .map { row ->
                val resolved = contactIndex[PhoneBlockingUtils.normalizeDigits(row.number)]
                val formattedNumber = T9DialMatcher.formatDialNumber(row.number.trim())
                val groupLabel = when {
                    row.dateEpochMs >= todayStart -> "Today"
                    row.dateEpochMs >= yesterdayStart -> "Yesterday"
                    else -> "Earlier"
                }
                val timeLabel = when {
                    row.dateEpochMs >= todayStart -> {
                        val deltaMin = ((nowEpochMs - row.dateEpochMs) / 60_000L).coerceAtLeast(0L)
                        when {
                            deltaMin < 1L -> "Just now"
                            deltaMin < 60L -> "$deltaMin min ago"
                            else -> timeFmt.format(Date(row.dateEpochMs))
                        }
                    }
                    row.dateEpochMs >= yesterdayStart -> timeFmt.format(Date(row.dateEpochMs))
                    else -> dateFmt.format(Date(row.dateEpochMs))
                }
                VoicemailEntry(
                    id = "vm-${row.id}",
                    contactId = resolved?.id,
                    displayName = resolved?.name,
                    phoneNumber = formattedNumber.ifEmpty { row.number },
                    groupLabel = groupLabel,
                    timeLabel = timeLabel,
                    durationSec = row.durationSec.coerceAtLeast(0L),
                    durationLabel = formatVoicemailDuration(row.durationSec),
                    transcript = row.transcription?.trim()?.takeIf { it.isNotEmpty() },
                    contentUri = row.contentUri?.trim()?.takeIf { it.isNotEmpty() },
                    hasAudioContent = row.hasContent && !row.contentUri.isNullOrBlank(),
                    isRead = row.isRead,
                    sourcePackage = row.sourcePackage?.trim()?.takeIf { it.isNotEmpty() },
                )
            }
    }

    private fun startOfDayEpochMs(epochMs: Long, days: Int = 0): Long {
        val cal = Calendar.getInstance()
        cal.timeInMillis = epochMs
        cal.add(Calendar.DAY_OF_MONTH, days)
        cal.set(Calendar.HOUR_OF_DAY, 0)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        return cal.timeInMillis
    }
}

/**
 * Abstraction over Android system ContactsContract / CallLog / TelecomManager providers.
 */
interface PhoneSystemProvider {
    fun permissionsSnapshot(): PhonePermissionsSnapshot
    fun readSystemContacts(): List<ContactEntry>?
    fun lookupContactByNumber(phoneNumber: String): ContactEntry? = null
    fun readSystemCallLogs(contacts: List<ContactEntry>): List<CallLogEntry>?
    fun insertSystemContact(name: String, phoneNumber: String, role: String?, isFavorite: Boolean): Boolean
    fun setContactStarred(contactId: String, starred: Boolean): Boolean = false
    fun canReadVoicemail(): Boolean = true
    fun voicemailReady(): Boolean = canReadVoicemail()
    fun readSystemVoicemails(contacts: List<ContactEntry>): List<VoicemailEntry>? = emptyList()
    fun markVoicemailRead(voicemailId: String): Boolean = false
    fun deleteSystemVoicemail(voicemailId: String): Boolean = false
    fun placeSystemCall(phoneNumber: String): CallPlaceOutcome
}

class NoOpPhoneSystemProvider : PhoneSystemProvider {
    override fun permissionsSnapshot(): PhonePermissionsSnapshot = PhonePermissionsSnapshot()
    override fun readSystemContacts(): List<ContactEntry>? = null
    override fun readSystemCallLogs(contacts: List<ContactEntry>): List<CallLogEntry>? = null
    override fun canReadVoicemail(): Boolean = false
    override fun readSystemVoicemails(contacts: List<ContactEntry>): List<VoicemailEntry>? = null
    override fun insertSystemContact(name: String, phoneNumber: String, role: String?, isFavorite: Boolean): Boolean = false
    override fun placeSystemCall(phoneNumber: String): CallPlaceOutcome = CallPlaceOutcome.FAILED
}

/**
 * Production Android OS provider querying real `ContactsContract.CommonDataKinds.Phone`,
 * writing via `ContentProviderOperation`, reading real `CallLog.Calls`, and placing calls via
 * `TelecomManager.placeCall` / `ACTION_DIAL`.
 */
class AndroidPhoneSystemProvider(private val context: Context) : PhoneSystemProvider {
    private val appContext = context.applicationContext

    override fun permissionsSnapshot(): PhonePermissionsSnapshot = PhonePermissionsSnapshot(
        readContacts = isGranted(Manifest.permission.READ_CONTACTS),
        writeContacts = isGranted(Manifest.permission.WRITE_CONTACTS),
        readCallLog = isGranted(Manifest.permission.READ_CALL_LOG),
        callPhone = isGranted(Manifest.permission.CALL_PHONE),
    )

    override fun readSystemContacts(): List<ContactEntry>? {
        if (!isGranted(Manifest.permission.READ_CONTACTS)) return null
        val resolver = appContext.contentResolver
        val emailsByContact = readEmailsByContactId()
        val orgsByContact = readOrganizationsByContactId()
        val rows = mutableListOf<RawContactPhoneRow>()
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER,
            ContactsContract.CommonDataKinds.Phone.TYPE,
            ContactsContract.CommonDataKinds.Phone.LABEL,
            ContactsContract.CommonDataKinds.Phone.STARRED,
            ContactsContract.CommonDataKinds.Phone.PHOTO_URI,
            ContactsContract.CommonDataKinds.Phone.PHOTO_THUMBNAIL_URI,
        )
        runCatching {
            resolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                projection,
                null,
                null,
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC",
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.CONTACT_ID)
                val nameIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                val typeIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.TYPE)
                val labelIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.LABEL)
                val starredIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.STARRED)
                val photoIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.PHOTO_URI)
                val thumbIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.PHOTO_THUMBNAIL_URI)
                while (cursor.moveToNext()) {
                    val contactId = if (idIdx >= 0) cursor.getString(idIdx).orEmpty() else ""
                    val displayName = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty() else ""
                    val number = if (numIdx >= 0) cursor.getString(numIdx).orEmpty() else ""
                    val phoneType = if (typeIdx >= 0) cursor.getInt(typeIdx) else ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE
                    val customLabel = if (labelIdx >= 0) cursor.getString(labelIdx) else null
                    val starred = starredIdx >= 0 && cursor.getInt(starredIdx) == 1
                    val photoUri = if (photoIdx >= 0) cursor.getString(photoIdx) else null
                    val thumbUri = if (thumbIdx >= 0) cursor.getString(thumbIdx) else null
                    rows += RawContactPhoneRow(
                        contactId = contactId,
                        displayName = displayName,
                        number = number,
                        phoneType = phoneType,
                        customLabel = customLabel,
                        starred = starred,
                        email = emailsByContact[contactId],
                        organization = orgsByContact[contactId],
                        photoUri = photoUri,
                        photoThumbnailUri = thumbUri,
                    )
                }
            }
        }
        return PhoneProviderMappers.mapContacts(rows)
    }

    override fun lookupContactByNumber(phoneNumber: String): ContactEntry? {
        if (!isGranted(Manifest.permission.READ_CONTACTS)) return null
        val cleaned = phoneNumber.trim()
        if (T9DialMatcher.digitsOnly(cleaned).length < 3) return null
        val lookupUri = Uri.withAppendedPath(
            ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
            Uri.encode(cleaned),
        )
        val projection = arrayOf(
            ContactsContract.PhoneLookup.CONTACT_ID,
            ContactsContract.PhoneLookup.DISPLAY_NAME,
            ContactsContract.PhoneLookup.NUMBER,
            ContactsContract.PhoneLookup.TYPE,
            ContactsContract.PhoneLookup.LABEL,
            ContactsContract.PhoneLookup.STARRED,
            ContactsContract.PhoneLookup.PHOTO_URI,
            ContactsContract.PhoneLookup.PHOTO_THUMBNAIL_URI,
        )
        var row: RawContactPhoneRow? = null
        runCatching {
            appContext.contentResolver.query(lookupUri, projection, null, null, null)?.use { cursor ->
                if (cursor.count == 1 && cursor.moveToFirst()) {
                    val idIdx = cursor.getColumnIndex(ContactsContract.PhoneLookup.CONTACT_ID)
                    val nameIdx = cursor.getColumnIndex(ContactsContract.PhoneLookup.DISPLAY_NAME)
                    val numIdx = cursor.getColumnIndex(ContactsContract.PhoneLookup.NUMBER)
                    val typeIdx = cursor.getColumnIndex(ContactsContract.PhoneLookup.TYPE)
                    val labelIdx = cursor.getColumnIndex(ContactsContract.PhoneLookup.LABEL)
                    val starredIdx = cursor.getColumnIndex(ContactsContract.PhoneLookup.STARRED)
                    val photoIdx = cursor.getColumnIndex(ContactsContract.PhoneLookup.PHOTO_URI)
                    val thumbIdx = cursor.getColumnIndex(ContactsContract.PhoneLookup.PHOTO_THUMBNAIL_URI)
                    val contactId = if (idIdx >= 0) cursor.getString(idIdx).orEmpty() else ""
                    val displayName = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty() else ""
                    val number = if (numIdx >= 0) cursor.getString(numIdx).orEmpty() else cleaned
                    val phoneType = if (typeIdx >= 0) cursor.getInt(typeIdx) else ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE
                    val customLabel = if (labelIdx >= 0) cursor.getString(labelIdx) else null
                    val starred = starredIdx >= 0 && cursor.getInt(starredIdx) == 1
                    val photoUri = if (photoIdx >= 0) cursor.getString(photoIdx) else null
                    val thumbUri = if (thumbIdx >= 0) cursor.getString(thumbIdx) else null
                    row = RawContactPhoneRow(
                        contactId = contactId,
                        displayName = displayName,
                        number = number.ifBlank { cleaned },
                        phoneType = phoneType,
                        customLabel = customLabel,
                        starred = starred,
                        email = readEmailForContact(contactId),
                        organization = readOrganizationForContact(contactId),
                        photoUri = photoUri,
                        photoThumbnailUri = thumbUri,
                    )
                }
            }
        }
        return row?.takeIf { PhoneBlockingUtils.numbersMatch(it.number, cleaned) }
            ?.let { PhoneProviderMappers.mapContacts(listOf(it)).firstOrNull() }
    }

    private fun readOrganizationForContact(contactId: String): String? {
        if (contactId.isBlank()) return null
        var label: String? = null
        runCatching {
            appContext.contentResolver.query(
                ContactsContract.Data.CONTENT_URI,
                arrayOf(
                    ContactsContract.CommonDataKinds.Organization.TITLE,
                    ContactsContract.CommonDataKinds.Organization.COMPANY,
                ),
                "${ContactsContract.Data.CONTACT_ID} = ? AND ${ContactsContract.Data.MIMETYPE} = ?",
                arrayOf(contactId, ContactsContract.CommonDataKinds.Organization.CONTENT_ITEM_TYPE),
                null,
            )?.use { cursor ->
                val titleIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Organization.TITLE)
                val companyIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Organization.COMPANY)
                while (cursor.moveToNext() && label == null) {
                    val title = if (titleIdx >= 0) cursor.getString(titleIdx)?.trim() else null
                    val company = if (companyIdx >= 0) cursor.getString(companyIdx)?.trim() else null
                    label = title?.takeIf { it.isNotEmpty() } ?: company?.takeIf { it.isNotEmpty() }
                }
            }
        }
        return label
    }

    private fun readEmailForContact(contactId: String): String? {
        if (contactId.isBlank()) return null
        var address: String? = null
        runCatching {
            appContext.contentResolver.query(
                ContactsContract.CommonDataKinds.Email.CONTENT_URI,
                arrayOf(ContactsContract.CommonDataKinds.Email.ADDRESS),
                "${ContactsContract.CommonDataKinds.Email.CONTACT_ID} = ?",
                arrayOf(contactId),
                null,
            )?.use { cursor ->
                val emailIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Email.ADDRESS)
                while (cursor.moveToNext() && address == null) {
                    val addr = if (emailIdx >= 0) cursor.getString(emailIdx)?.trim() else null
                    if (!addr.isNullOrEmpty()) {
                        address = addr
                    }
                }
            }
        }
        return address
    }

    private fun readOrganizationsByContactId(): Map<String, String> {
        val result = HashMap<String, String>()
        runCatching {
            appContext.contentResolver.query(
                ContactsContract.Data.CONTENT_URI,
                arrayOf(
                    ContactsContract.Data.CONTACT_ID,
                    ContactsContract.CommonDataKinds.Organization.TITLE,
                    ContactsContract.CommonDataKinds.Organization.COMPANY,
                ),
                "${ContactsContract.Data.MIMETYPE} = ?",
                arrayOf(ContactsContract.CommonDataKinds.Organization.CONTENT_ITEM_TYPE),
                null,
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndex(ContactsContract.Data.CONTACT_ID)
                val titleIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Organization.TITLE)
                val companyIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Organization.COMPANY)
                while (cursor.moveToNext()) {
                    val id = if (idIdx >= 0) cursor.getString(idIdx) else null
                    val title = if (titleIdx >= 0) cursor.getString(titleIdx)?.trim() else null
                    val company = if (companyIdx >= 0) cursor.getString(companyIdx)?.trim() else null
                    val label = title?.takeIf { it.isNotEmpty() } ?: company?.takeIf { it.isNotEmpty() }
                    if (!id.isNullOrBlank() && label != null && !result.containsKey(id)) {
                        result[id] = label
                    }
                }
            }
        }
        return result
    }

    private fun readEmailsByContactId(): Map<String, String> {
        val result = HashMap<String, String>()
        runCatching {
            appContext.contentResolver.query(
                ContactsContract.CommonDataKinds.Email.CONTENT_URI,
                arrayOf(
                    ContactsContract.CommonDataKinds.Email.CONTACT_ID,
                    ContactsContract.CommonDataKinds.Email.ADDRESS,
                ),
                null,
                null,
                null,
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Email.CONTACT_ID)
                val emailIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Email.ADDRESS)
                while (cursor.moveToNext()) {
                    val id = if (idIdx >= 0) cursor.getString(idIdx) else null
                    val addr = if (emailIdx >= 0) cursor.getString(emailIdx) else null
                    if (!id.isNullOrBlank() && !addr.isNullOrBlank() && !result.containsKey(id)) {
                        result[id] = addr
                    }
                }
            }
        }
        return result
    }

    @SuppressLint("MissingPermission")
    override fun readSystemCallLogs(contacts: List<ContactEntry>): List<CallLogEntry>? {
        if (!isGranted(Manifest.permission.READ_CALL_LOG)) return null
        val rows = mutableListOf<RawCallLogRow>()
        val projection = arrayOf(
            CallLog.Calls._ID,
            CallLog.Calls.CACHED_NAME,
            CallLog.Calls.NUMBER,
            CallLog.Calls.TYPE,
            CallLog.Calls.DATE,
            CallLog.Calls.DURATION,
        )
        val cursor = appContext.contentResolver.query(
            CallLog.Calls.CONTENT_URI,
            projection,
            null,
            null,
            "${CallLog.Calls.DATE} DESC",
        ) ?: return null
        cursor.use {
            val idIdx = cursor.getColumnIndex(CallLog.Calls._ID)
            val nameIdx = cursor.getColumnIndex(CallLog.Calls.CACHED_NAME)
            val numIdx = cursor.getColumnIndex(CallLog.Calls.NUMBER)
            val typeIdx = cursor.getColumnIndex(CallLog.Calls.TYPE)
            val dateIdx = cursor.getColumnIndex(CallLog.Calls.DATE)
            val durIdx = cursor.getColumnIndex(CallLog.Calls.DURATION)
            var count = 0
            while (count < 60 && cursor.moveToNext()) {
                count += 1
                rows += RawCallLogRow(
                    id = if (idIdx >= 0) cursor.getString(idIdx).orEmpty() else count.toString(),
                    cachedName = if (nameIdx >= 0) cursor.getString(nameIdx) else null,
                    number = if (numIdx >= 0) cursor.getString(numIdx).orEmpty() else "",
                    callType = if (typeIdx >= 0) cursor.getInt(typeIdx) else CallLog.Calls.INCOMING_TYPE,
                    dateEpochMs = if (dateIdx >= 0) cursor.getLong(dateIdx) else System.currentTimeMillis(),
                    durationSec = if (durIdx >= 0) cursor.getLong(durIdx) else 0L,
                )
            }
        }
        return PhoneProviderMappers.mapCallLogs(rows, contacts, System.currentTimeMillis())
    }

    override fun insertSystemContact(
        name: String,
        phoneNumber: String,
        role: String?,
        isFavorite: Boolean,
    ): Boolean {
        if (!isGranted(Manifest.permission.WRITE_CONTACTS)) return false
        val ops = ArrayList<ContentProviderOperation>()
        ops.add(
            ContentProviderOperation.newInsert(ContactsContract.RawContacts.CONTENT_URI)
                .withValue(ContactsContract.RawContacts.ACCOUNT_TYPE, null)
                .withValue(ContactsContract.RawContacts.ACCOUNT_NAME, null)
                .withValue(ContactsContract.RawContacts.STARRED, if (isFavorite) 1 else 0)
                .build(),
        )
        ops.add(
            ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                .withValue(
                    ContactsContract.Data.MIMETYPE,
                    ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE,
                )
                .withValue(ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME, name)
                .build(),
        )
        ops.add(
            ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                .withValue(
                    ContactsContract.Data.MIMETYPE,
                    ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE,
                )
                .withValue(ContactsContract.CommonDataKinds.Phone.NUMBER, phoneNumber)
                .withValue(
                    ContactsContract.CommonDataKinds.Phone.TYPE,
                    ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE,
                )
                .build(),
        )
        if (!role.isNullOrBlank()) {
            ops.add(
                ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                    .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                    .withValue(
                        ContactsContract.Data.MIMETYPE,
                        ContactsContract.CommonDataKinds.Organization.CONTENT_ITEM_TYPE,
                    )
                    .withValue(ContactsContract.CommonDataKinds.Organization.TITLE, role.trim())
                    .build(),
            )
        }
        return runCatching {
            val result = appContext.contentResolver.applyBatch(ContactsContract.AUTHORITY, ops)
            result.size == ops.size && result.all { it.uri != null }
        }.getOrDefault(false)
    }

    override fun setContactStarred(contactId: String, starred: Boolean): Boolean {
        if (!isGranted(Manifest.permission.WRITE_CONTACTS)) return false
        val numericId = contactId.removePrefix("sys-").toLongOrNull() ?: return false
        val contactUri = ContentUris.withAppendedId(ContactsContract.Contacts.CONTENT_URI, numericId)
        val values = ContentValues().apply {
            put(ContactsContract.Contacts.STARRED, if (starred) 1 else 0)
        }
        return runCatching {
            appContext.contentResolver.update(contactUri, values, null, null) > 0
        }.getOrDefault(false)
    }

    // spec/app/phone/index.md, "The Voicemail tab is offered only while the carrier's visual voicemail is ready"
    @SuppressLint("MissingPermission")
    override fun voicemailReady(): Boolean {
        if (!canReadVoicemail()) return false
        val account = try {
            appContext.getSystemService(TelecomManager::class.java)?.getDefaultOutgoingPhoneAccount("tel")
        } catch (_: RuntimeException) {
            null
        }
        val projection = arrayOf(
            VoicemailContract.Status.PHONE_ACCOUNT_COMPONENT_NAME,
            VoicemailContract.Status.PHONE_ACCOUNT_ID,
        )
        return try {
            appContext.contentResolver.query(
                VoicemailContract.Status.CONTENT_URI,
                projection,
                "${VoicemailContract.Status.CONFIGURATION_STATE} = ?",
                arrayOf(VoicemailContract.Status.CONFIGURATION_STATE_OK.toString()),
                null,
            )?.use { cursor ->
                var ready = false
                while (cursor.moveToNext()) {
                    if (cursor.position >= 32) return false
                    if (account == null || cursor.isNull(1) || (cursor.getString(1) == account.id &&
                            (cursor.isNull(0) || ComponentName.unflattenFromString(cursor.getString(0)) == account.componentName))
                    ) ready = true
                }
                ready
            } ?: false
        } catch (_: RuntimeException) {
            false
        }
    }

    @SuppressLint("MissingPermission")
    override fun readSystemVoicemails(contacts: List<ContactEntry>): List<VoicemailEntry>? {
        if (!canReadVoicemail()) return null
        val rows = mutableListOf<RawVoicemailRow>()
        val projection = arrayOf(
            VoicemailContract.Voicemails._ID,
            VoicemailContract.Voicemails.NUMBER,
            VoicemailContract.Voicemails.DATE,
            VoicemailContract.Voicemails.DURATION,
            VoicemailContract.Voicemails.TRANSCRIPTION,
            VoicemailContract.Voicemails.HAS_CONTENT,
            VoicemailContract.Voicemails.IS_READ,
            VoicemailContract.Voicemails.SOURCE_PACKAGE,
        )
        val queried = runCatching {
            appContext.contentResolver.query(
                VoicemailContract.Voicemails.CONTENT_URI,
                projection,
                "${VoicemailContract.Voicemails.DELETED} = 0",
                null,
                "${VoicemailContract.Voicemails.DATE} DESC",
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndex(VoicemailContract.Voicemails._ID)
                val numIdx = cursor.getColumnIndex(VoicemailContract.Voicemails.NUMBER)
                val dateIdx = cursor.getColumnIndex(VoicemailContract.Voicemails.DATE)
                val durIdx = cursor.getColumnIndex(VoicemailContract.Voicemails.DURATION)
                val transIdx = cursor.getColumnIndex(VoicemailContract.Voicemails.TRANSCRIPTION)
                val hasContentIdx = cursor.getColumnIndex(VoicemailContract.Voicemails.HAS_CONTENT)
                val readIdx = cursor.getColumnIndex(VoicemailContract.Voicemails.IS_READ)
                val srcIdx = cursor.getColumnIndex(VoicemailContract.Voicemails.SOURCE_PACKAGE)
                var count = 0
                while (cursor.moveToNext() && count < 60) {
                    count += 1
                    val rawId = if (idIdx >= 0) cursor.getLong(idIdx) else -1L
                    val contentUri = if (rawId >= 0L) {
                        ContentUris.withAppendedId(VoicemailContract.Voicemails.CONTENT_URI, rawId).toString()
                    } else {
                        null
                    }
                    rows += RawVoicemailRow(
                        id = if (rawId >= 0L) rawId.toString() else count.toString(),
                        number = if (numIdx >= 0) cursor.getString(numIdx).orEmpty() else "",
                        dateEpochMs = if (dateIdx >= 0) cursor.getLong(dateIdx) else System.currentTimeMillis(),
                        durationSec = if (durIdx >= 0) cursor.getLong(durIdx) else 0L,
                        transcription = if (transIdx >= 0) cursor.getString(transIdx) else null,
                        contentUri = contentUri,
                        hasContent = hasContentIdx >= 0 && cursor.getInt(hasContentIdx) == 1,
                        isRead = readIdx >= 0 && cursor.getInt(readIdx) == 1,
                        sourcePackage = if (srcIdx >= 0) cursor.getString(srcIdx) else null,
                    )
                }
            } ?: return null
            true
        }.getOrDefault(false)
        if (!queried) return null
        return PhoneProviderMappers.mapVoicemails(rows, contacts, System.currentTimeMillis())
    }

    @SuppressLint("MissingPermission")
    override fun markVoicemailRead(voicemailId: String): Boolean {
        if (!hasVoicemailAccess("com.android.voicemail.permission.WRITE_VOICEMAIL")) return false
        val numericId = voicemailId.removePrefix("vm-").toLongOrNull() ?: return false
        val uri = ContentUris.withAppendedId(VoicemailContract.Voicemails.CONTENT_URI, numericId)
        val values = ContentValues().apply {
            put(VoicemailContract.Voicemails.IS_READ, 1)
        }
        return runCatching {
            appContext.contentResolver.update(uri, values, null, null) > 0
        }.getOrDefault(false)
    }

    @SuppressLint("MissingPermission")
    override fun deleteSystemVoicemail(voicemailId: String): Boolean {
        if (!hasVoicemailAccess("com.android.voicemail.permission.WRITE_VOICEMAIL")) return false
        val numericId = voicemailId.removePrefix("vm-").toLongOrNull() ?: return false
        val uri = ContentUris.withAppendedId(VoicemailContract.Voicemails.CONTENT_URI, numericId)
        return runCatching {
            appContext.contentResolver.delete(uri, null, null) > 0
        }.getOrDefault(false)
    }

    @SuppressLint("MissingPermission")
    override fun placeSystemCall(phoneNumber: String): CallPlaceOutcome {
        val number = AlphaDialHandoff.dialText(phoneNumber)
        if (number.none { it in '0'..'9' }) return CallPlaceOutcome.FAILED
        val telecom = appContext.getSystemService(TelecomManager::class.java)
        val phone = appContext.getSystemService(TelephonyManager::class.java)
        val emergency = runCatching { phone?.isEmergencyNumber(number) }.getOrNull()
        val canPlace = isGranted(Manifest.permission.CALL_PHONE) && runCatching {
            appContext.getSystemService(RoleManager::class.java)?.isRoleHeld(RoleManager.ROLE_DIALER) == true &&
                telecom?.defaultDialerPackage == appContext.packageName
        }.getOrDefault(false)
        val service = carrierReady(phone)
        val inCall = if (TelecomCallBridge.liveCall.value != null) true
            else if (canPlace || isGranted(Manifest.permission.READ_PHONE_STATE)) runCatching { telecom?.isInCall }.getOrNull()
            else null
        val route = ownerCallRoute(canPlace, inCall, service, emergency)
        if (route == CallRoute.BLOCKED) return CallPlaceOutcome.FAILED
        val uri = Uri.fromParts("tel", number, null)
        if (route == CallRoute.DIALER) return openSystemDialer(telecom, uri, emergency == true)
        if (telecom == null) return CallPlaceOutcome.FAILED
        return placeThroughTelecom(telecom, uri) ?: openSystemDialer(telecom, uri, false)
    }

    /** Null when Android does not let Phone place this call itself. */
    @SuppressLint("MissingPermission")
    private fun placeThroughTelecom(telecom: TelecomManager, uri: Uri): CallPlaceOutcome? = try {
        telecom.placeCall(uri, Bundle())
        CallPlaceOutcome.TELECOM_PLACED
    } catch (_: SecurityException) {
        null
    } catch (_: IllegalArgumentException) {
        CallPlaceOutcome.FAILED
    } catch (_: RuntimeException) {
        CallPlaceOutcome.UNKNOWN
    }

    @SuppressLint("MissingPermission")
    private fun carrierReady(phone: TelephonyManager?): Boolean? {
        if (phone == null) return null
        return runCatching {
            if (!phone.isVoiceCapable) return false
            val lines = appContext.getSystemService(SubscriptionManager::class.java)?.activeSubscriptionInfoList
                ?: return null
            var unknown = false
            for (line in lines) {
                val state = runCatching { phone.createForSubscriptionId(line.subscriptionId).serviceState }.getOrNull()
                if (state?.state == ServiceState.STATE_IN_SERVICE) return true
                if (state == null) unknown = true
            }
            if (unknown) null else false
        }.getOrNull()
    }

    private fun openSystemDialer(telecom: TelecomManager?, uri: Uri, emergency: Boolean): CallPlaceOutcome {
        val system = runCatching { telecom?.systemDialerPackage }.getOrNull()
        val preferred = runCatching { telecom?.defaultDialerPackage }.getOrNull()
        if (TelecomCallBridge.liveCall.value != null) return CallPlaceOutcome.FAILED
        val target = externalDialer(appContext.packageName, system, preferred, emergency)
        if (target == null) {
            val isDialScreen = appContext.packageName == system || appContext.packageName == preferred
            if (telecom == null || !isDialScreen) return CallPlaceOutcome.FAILED
            return placeThroughTelecom(telecom, uri) ?: CallPlaceOutcome.FAILED
        }
        val dial = Intent(Intent.ACTION_DIAL, uri).setPackage(target)
        return try {
            appContext.startActivity(dial.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            CallPlaceOutcome.DIALER_OPENED
        } catch (_: android.content.ActivityNotFoundException) {
            CallPlaceOutcome.FAILED
        } catch (_: SecurityException) {
            CallPlaceOutcome.FAILED
        }
    }

    override fun canReadVoicemail() = hasVoicemailAccess("com.android.voicemail.permission.READ_VOICEMAIL")

    private fun hasVoicemailAccess(permission: String): Boolean {
        val roles = appContext.getSystemService(RoleManager::class.java) ?: return false
        return roles.isRoleHeld(RoleManager.ROLE_DIALER) &&
            (Build.VERSION.SDK_INT < 31 || isGranted(permission))
    }

    private fun isGranted(permission: String): Boolean {
        return ContextCompat.checkSelfPermission(appContext, permission) == PackageManager.PERMISSION_GRANTED
    }
}

/**
 * Shared Telecom call bridge populated by [AlphaInCallService] when Alpha Phone holds `ROLE_DIALER`.
 */
object TelecomCallBridge {
    private val _liveCall = MutableStateFlow<ActiveCallState?>(null)
    val liveCall: StateFlow<ActiveCallState?> = _liveCall.asStateFlow()

    private data class TrackedCall(val callback: Call.Callback, var state: Int, val token: Long)

    private val calls = linkedMapOf<Call, TrackedCall>()
    private var nextToken = 0L
    private var currentCall: Call? = null
    private var lineAccounts: List<PhoneAccountHandle> = emptyList()
    private var serviceRef: AlphaInCallService? = null
    private var muted = false
    private var speaker = false

    internal fun isRingingCallState(state: Int): Boolean = state == Call.STATE_RINGING

    internal fun <T> selectCall(states: Map<T, Int>): T? =
        states.entries.filterNot { it.value == Call.STATE_DISCONNECTED || it.value == Call.STATE_DISCONNECTING }
            .maxByOrNull {
                when (it.value) {
                    Call.STATE_RINGING -> 5
                    Call.STATE_DIALING, Call.STATE_CONNECTING, Call.STATE_SELECT_PHONE_ACCOUNT -> 4
                    Call.STATE_ACTIVE -> 3
                    Call.STATE_HOLDING -> 2
                    else -> 1
                }
            }?.key

    internal fun attachService(service: AlphaInCallService) {
        serviceRef = service
    }

    internal fun detachService(service: AlphaInCallService) {
        if (serviceRef !== service) return
        calls.forEach { (call, tracked) -> runCatching { call.unregisterCallback(tracked.callback) } }
        calls.clear()
        serviceRef = null
        muted = false
        speaker = false
        publish()
    }

    internal fun onCallAdded(call: Call) {
        if (call in calls) return
        val callback = object : Call.Callback() {
            override fun onStateChanged(updatedCall: Call, state: Int) {
                val tracked = calls[updatedCall] ?: return
                if (tracked.callback !== this) return
                tracked.state = state
                publish()
            }

            override fun onDetailsChanged(updatedCall: Call, details: Call.Details) {
                if (calls[updatedCall]?.callback === this) publish()
            }
        }
        calls[call] = TrackedCall(callback, readCallState(call), ++nextToken)
        call.registerCallback(callback)
        publish()
    }

    internal fun onCallRemoved(call: Call) {
        val tracked = calls.remove(call) ?: return
        runCatching { call.unregisterCallback(tracked.callback) }
        publish()
    }

    internal fun onAudioChanged(service: AlphaInCallService, isMuted: Boolean? = null, isSpeaker: Boolean? = null) {
        if (service !== serviceRef) return
        if (isMuted != null) muted = isMuted
        if (isSpeaker != null) speaker = isSpeaker
        _liveCall.value = _liveCall.value?.copy(isMuted = muted, isSpeakerOn = speaker)
    }

    private fun publish() {
        val call = selectCall(calls.mapValues { it.value.state })
        currentCall = call
        lineAccounts = emptyList()
        if (call == null) {
            _liveCall.value = null
            return
        }
        val tracked = calls.getValue(call)
        val telecom = serviceRef?.getSystemService(TelecomManager::class.java)
        if (tracked.state == Call.STATE_SELECT_PHONE_ACCOUNT) lineAccounts = selectableAccounts(call, telecom)
        val number = T9DialMatcher.formatDialNumber(call.details?.handle?.schemeSpecificPart.orEmpty())
        val display = call.details?.callerDisplayName?.takeIf { it.isNotBlank() } ?: number.ifBlank { "Active call" }
        _liveCall.value = ActiveCallState(
            token = tracked.token,
            displayName = display,
            phoneNumber = number,
            isIncomingRinging = isRingingCallState(tracked.state),
            isHeld = tracked.state == Call.STATE_HOLDING,
            connectedAtMs = call.details?.connectTimeMillis?.takeIf { tracked.state == Call.STATE_ACTIVE && it > 0L },
            isMuted = muted,
            isSpeakerOn = speaker,
            lines = lineAccounts.mapIndexed { index, account -> lineLabel(telecom, account) ?: "SIM ${index + 1}" },
        )
    }

    @Suppress("DEPRECATION")
    @SuppressLint("MissingPermission")
    private fun selectableAccounts(call: Call, telecom: TelecomManager?): List<PhoneAccountHandle> =
        call.details?.intentExtras?.let {
            BundleCompat.getParcelableArrayList(it, Call.AVAILABLE_PHONE_ACCOUNTS, PhoneAccountHandle::class.java)
        }?.takeIf { it.isNotEmpty() }
            ?: runCatching { telecom?.callCapablePhoneAccounts }.getOrNull().orEmpty()

    private fun lineLabel(telecom: TelecomManager?, account: PhoneAccountHandle): String? {
        val line = runCatching { telecom?.getPhoneAccount(account) }.getOrNull() ?: return null
        val number = line.address?.schemeSpecificPart?.let(T9DialMatcher::formatDialNumber)
        return listOfNotNull(line.label?.toString(), number).filter { it.isNotBlank() }.joinToString(" · ").ifEmpty { null }
    }

    @Suppress("DEPRECATION")
    private fun readCallState(call: Call): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            call.details?.state ?: Call.STATE_NEW
        } else {
            call.state
        }
    }

    fun answerActiveCall(): Boolean {
        val call = currentCall ?: return false
        return runCatching {
            when (readCallState(call)) {
                Call.STATE_RINGING -> call.answer(VideoProfile.STATE_AUDIO_ONLY)
                Call.STATE_HOLDING -> call.unhold()
                else -> return false
            }
            true
        }.getOrDefault(false)
    }

    fun chooseLine(index: Int): Boolean {
        val call = currentCall ?: return false
        val account = lineAccounts.getOrNull(index) ?: return false
        lineAccounts = emptyList()
        return runCatching { call.phoneAccountSelected(account, false) }.isSuccess
    }

    fun endOrRejectActiveCall(): Boolean {
        val call = currentCall ?: return false
        return runCatching {
            if (isRingingCallState(readCallState(call))) call.reject(false, null) else call.disconnect()
        }.isSuccess
    }

    fun toggleMuted(): Boolean {
        val current = _liveCall.value ?: return false
        val service = serviceRef ?: return false
        return runCatching { service.setMuted(!current.isMuted) }.isSuccess
    }

    fun toggleSpeaker(): Boolean {
        val current = _liveCall.value ?: return false
        return serviceRef?.requestSpeaker(!current.isSpeakerOn) == true
    }
}

/**
 * Real Android `InCallService` enabling `AlphaNativePhone` as a `ROLE_DIALER` default phone app.
 */
open class AlphaInCallService : InCallService() {
    private var availableEndpoints: List<CallEndpoint> = emptyList()

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onCallAudioStateChanged(audioState: CallAudioState) {
        super.onCallAudioStateChanged(audioState)
        if (Build.VERSION.SDK_INT < 34) {
            TelecomCallBridge.onAudioChanged(this, audioState.isMuted, audioState.route == CallAudioState.ROUTE_SPEAKER)
        }
    }

    override fun onAvailableCallEndpointsChanged(availableEndpoints: MutableList<CallEndpoint>) {
        this.availableEndpoints = availableEndpoints.toList()
    }

    @androidx.annotation.RequiresApi(34)
    override fun onCallEndpointChanged(callEndpoint: CallEndpoint) {
        TelecomCallBridge.onAudioChanged(this, isSpeaker = callEndpoint.endpointType == CallEndpoint.TYPE_SPEAKER)
    }

    override fun onMuteStateChanged(isMuted: Boolean) {
        TelecomCallBridge.onAudioChanged(this, isMuted = isMuted)
    }

    @Suppress("DEPRECATION")
    internal fun requestSpeaker(enabled: Boolean): Boolean {
        return runCatching {
            if (Build.VERSION.SDK_INT >= 34) {
                val endpoint = if (enabled) {
                    availableEndpoints.firstOrNull { it.endpointType == CallEndpoint.TYPE_SPEAKER }
                } else {
                    availableEndpoints.firstOrNull { it.endpointType == CallEndpoint.TYPE_EARPIECE }
                        ?: availableEndpoints.firstOrNull { it.endpointType != CallEndpoint.TYPE_SPEAKER }
                } ?: return false
                requestCallEndpointChange(endpoint, mainExecutor, object : OutcomeReceiver<Void?, CallEndpointException> {
                    override fun onResult(result: Void?) = Unit
                    override fun onError(error: CallEndpointException) = Unit
                })
            } else {
                setAudioRoute(if (enabled) CallAudioState.ROUTE_SPEAKER else CallAudioState.ROUTE_WIRED_OR_EARPIECE)
            }
        }.isSuccess
    }

    override fun onBind(intent: Intent?): android.os.IBinder? {
        TelecomCallBridge.attachService(this)
        return super.onBind(intent)
    }

    override fun onUnbind(intent: Intent?): Boolean {
        availableEndpoints = emptyList()
        TelecomCallBridge.detachService(this)
        return super.onUnbind(intent)
    }

    override fun onCallAdded(call: Call) {
        super.onCallAdded(call)
        TelecomCallBridge.onCallAdded(call)
        val launchIntent = Intent(this, PhoneActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        runCatching { startActivity(launchIntent) }
    }

    override fun onCallRemoved(call: Call) {
        super.onCallRemoved(call)
        TelecomCallBridge.onCallRemoved(call)
    }
}
