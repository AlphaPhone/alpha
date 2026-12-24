package ai.alphacompute.nativeapp.contacts

import android.Manifest
import android.content.ContentProviderOperation
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds
import android.provider.ContactsContract.Contacts
import android.provider.ContactsContract.Data
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import java.util.Locale

data class RawContactBaseRow(
    val contactId: String,
    val lookupKey: String?,
    val displayName: String,
    val starred: Boolean,
    val photoUri: String? = null,
    val photoThumbnailUri: String? = null,
    val modifiedAtMs: Long? = null,
)

data class RawContactPhoneRow(
    val contactId: String,
    val number: String,
    val phoneType: Int,
    val customLabel: String? = null,
)

data class RawContactEmailRow(
    val contactId: String,
    val address: String,
    val emailType: Int,
    val customLabel: String? = null,
)

data class RawContactOrgRow(
    val contactId: String,
    val company: String?,
    val title: String?,
)

object ContactsProviderMappers {
    fun mapPhoneLabel(phoneType: Int, customLabel: String?): String {
        if (!customLabel.isNullOrBlank()) return customLabel.trim()
        return PhoneKind.fromAndroidType(phoneType).label
    }

    fun mapEmailLabel(emailType: Int, customLabel: String?): String {
        if (!customLabel.isNullOrBlank()) return customLabel.trim()
        return EmailKind.fromAndroidType(emailType).label
    }

    fun assembleContacts(
        baseRows: List<RawContactBaseRow>,
        phoneRows: List<RawContactPhoneRow>,
        emailRows: List<RawContactEmailRow>,
        orgRows: List<RawContactOrgRow> = emptyList(),
        notesByContactId: Map<String, String> = emptyMap(),
        addressesByContactId: Map<String, String> = emptyMap(),
    ): List<ContactRecord> {
        val phonesByContact = HashMap<String, MutableList<ContactPhone>>()
        for (row in phoneRows) {
            val formatted = ContactsOrganizer.formatPhoneNumber(row.number)
            if (formatted.isEmpty()) continue
            val list = phonesByContact.getOrPut(row.contactId) { mutableListOf() }
            val destination = ContactsOrganizer.dialableNumber(formatted)
            val alreadyPresent = list.any {
                it.number == formatted || (destination.isNotEmpty() && ContactsOrganizer.dialableNumber(it.number) == destination)
            }
            if (!alreadyPresent) {
                list += ContactPhone(
                    number = formatted,
                    label = mapPhoneLabel(row.phoneType, row.customLabel),
                    type = PhoneKind.fromAndroidType(row.phoneType),
                    androidType = row.phoneType,
                )
            }
        }

        val emailsByContact = HashMap<String, MutableList<ContactEmail>>()
        for (row in emailRows) {
            val addr = row.address.trim()
            if (addr.isEmpty()) continue
            val list = emailsByContact.getOrPut(row.contactId) { mutableListOf() }
            if (list.none { it.address.equals(addr, ignoreCase = true) }) {
                list += ContactEmail(
                    address = addr,
                    label = mapEmailLabel(row.emailType, row.customLabel),
                    type = EmailKind.fromAndroidType(row.emailType),
                    androidType = row.emailType,
                )
            }
        }

        val orgByContact = HashMap<String, RawContactOrgRow>()
        for (row in orgRows) {
            if (!orgByContact.containsKey(row.contactId)) {
                orgByContact[row.contactId] = row
            }
        }

        val seen = LinkedHashMap<String, ContactRecord>()
        for (base in baseRows) {
            val id = base.contactId.trim()
            if (id.isEmpty() || seen.containsKey(id)) continue
            val phones = phonesByContact[id].orEmpty()
            val emails = emailsByContact[id].orEmpty()
            val cleanName = base.displayName.trim()
                .ifEmpty { phones.firstOrNull()?.number.orEmpty() }
                .ifEmpty { emails.firstOrNull()?.address.orEmpty() }
            if (cleanName.isEmpty()) continue
            val org = orgByContact[id]
            seen[id] = ContactRecord(
                id = "sys-$id",
                lookupKey = base.lookupKey?.takeIf { it.isNotBlank() },
                displayName = cleanName,
                phones = phones,
                emails = emails,
                company = org?.company?.trim().orEmpty(),
                jobTitle = org?.title?.trim().orEmpty(),
                address = addressesByContactId[id]?.trim().orEmpty(),
                notes = notesByContactId[id]?.trim().orEmpty(),
                isFavorite = base.starred,
                photoUri = base.photoUri?.trim()?.takeIf { it.isNotEmpty() },
                photoThumbnailUri = base.photoThumbnailUri?.trim()?.takeIf { it.isNotEmpty() },
                modifiedAtMs = base.modifiedAtMs,
            )
        }
        return seen.values.sortedBy { it.displayName.lowercase(Locale.ROOT) }
    }
}

interface ContactsSystemProvider {
    fun permissionsSnapshot(): ContactsPermissionsSnapshot
    fun readContacts(): List<ContactRecord>?
    fun insertContact(contact: ContactRecord): String?
    fun updateContact(contact: ContactRecord, original: ContactRecord): Boolean
    fun deleteContact(contact: ContactRecord): Boolean
    fun setFavorite(contact: ContactRecord, starred: Boolean): Boolean
}

class NoOpContactsSystemProvider : ContactsSystemProvider {
    override fun permissionsSnapshot(): ContactsPermissionsSnapshot = ContactsPermissionsSnapshot()
    override fun readContacts(): List<ContactRecord>? = null
    override fun insertContact(contact: ContactRecord): String? = null
    override fun updateContact(contact: ContactRecord, original: ContactRecord): Boolean = false
    override fun deleteContact(contact: ContactRecord): Boolean = false
    override fun setFavorite(contact: ContactRecord, starred: Boolean): Boolean = false
}

class AndroidContactsSystemProvider(context: Context) : ContactsSystemProvider {
    private val appContext = context.applicationContext

    override fun permissionsSnapshot(): ContactsPermissionsSnapshot = ContactsPermissionsSnapshot(
        readContacts = isGranted(Manifest.permission.READ_CONTACTS),
        writeContacts = isGranted(Manifest.permission.WRITE_CONTACTS),
    )

    override fun readContacts(): List<ContactRecord>? {
        if (!isGranted(Manifest.permission.READ_CONTACTS)) return null
        return runCatching {
            val baseRows = readBaseContacts()
            val phones = mutableListOf<RawContactPhoneRow>()
            val emails = mutableListOf<RawContactEmailRow>()
            val organizations = mutableListOf<RawContactOrgRow>()
            val notes = mutableMapOf<String, String>()
            val addresses = mutableMapOf<String, String>()
            val kinds = arrayOf(
                CommonDataKinds.Phone.CONTENT_ITEM_TYPE,
                CommonDataKinds.Email.CONTENT_ITEM_TYPE,
                CommonDataKinds.Organization.CONTENT_ITEM_TYPE,
                CommonDataKinds.Note.CONTENT_ITEM_TYPE,
                CommonDataKinds.StructuredPostal.CONTENT_ITEM_TYPE,
            )
            val cursor = appContext.contentResolver.query(
                Data.CONTENT_URI,
                arrayOf(Data.CONTACT_ID, Data.MIMETYPE, Data.DATA1, Data.DATA2, Data.DATA3, Data.DATA4),
                "${Data.MIMETYPE} IN (${kinds.joinToString { "?" }})",
                kinds,
                "${Data.IS_SUPER_PRIMARY} DESC, ${Data.IS_PRIMARY} DESC, ${Data._ID} ASC",
            )
            requireNotNull(cursor).use {
                while (it.moveToNext()) {
                    val id = it.getString(0) ?: continue
                    val primary = it.getString(2).orEmpty().trim()
                    when (it.getString(1)) {
                        CommonDataKinds.Phone.CONTENT_ITEM_TYPE -> phones += RawContactPhoneRow(
                            id, primary, it.getInt(3), it.getString(4),
                        )
                        CommonDataKinds.Email.CONTENT_ITEM_TYPE -> emails += RawContactEmailRow(
                            id, primary, it.getInt(3), it.getString(4),
                        )
                        CommonDataKinds.Organization.CONTENT_ITEM_TYPE -> {
                            val title = it.getString(5)
                            if (primary.isNotEmpty() || !title.isNullOrBlank()) {
                                organizations += RawContactOrgRow(id, primary, title)
                            }
                        }
                        CommonDataKinds.Note.CONTENT_ITEM_TYPE -> if (primary.isNotEmpty()) {
                            notes.putIfAbsent(id, primary)
                        }
                        CommonDataKinds.StructuredPostal.CONTENT_ITEM_TYPE -> if (primary.isNotEmpty()) {
                            addresses.putIfAbsent(id, primary)
                        }
                    }
                }
            }
            ContactsProviderMappers.assembleContacts(baseRows, phones, emails, organizations, notes, addresses)
        }.getOrNull()
    }

    override fun insertContact(contact: ContactRecord): String? {
        if (!isGranted(Manifest.permission.WRITE_CONTACTS)) return null
        val ops = ArrayList<ContentProviderOperation>()
        ops.add(
            ContentProviderOperation.newInsert(ContactsContract.RawContacts.CONTENT_URI)
                .withValue(ContactsContract.RawContacts.ACCOUNT_TYPE, null)
                .withValue(ContactsContract.RawContacts.ACCOUNT_NAME, null)
                .withValue(ContactsContract.RawContacts.STARRED, if (contact.isFavorite) 1 else 0)
                .build(),
        )
        ops.add(
            ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                .withValue(
                    ContactsContract.Data.MIMETYPE,
                    ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE,
                )
                .withValue(ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME, contact.displayName)
                .build(),
        )
        for (phone in contact.phones) {
            ops.add(
                ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                    .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                    .withValue(
                        ContactsContract.Data.MIMETYPE,
                        ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE,
                    )
                    .withValue(ContactsContract.CommonDataKinds.Phone.NUMBER, phone.number)
                    .withValue(ContactsContract.CommonDataKinds.Phone.TYPE, phone.type.androidType)
                    .build(),
            )
        }
        for (email in contact.emails) {
            ops.add(
                ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                    .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                    .withValue(
                        ContactsContract.Data.MIMETYPE,
                        ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE,
                    )
                    .withValue(ContactsContract.CommonDataKinds.Email.ADDRESS, email.address)
                    .withValue(ContactsContract.CommonDataKinds.Email.TYPE, email.type.androidType)
                    .build(),
            )
        }
        if (contact.company.isNotBlank() || contact.jobTitle.isNotBlank()) {
            ops.add(
                ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                    .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                    .withValue(
                        ContactsContract.Data.MIMETYPE,
                        ContactsContract.CommonDataKinds.Organization.CONTENT_ITEM_TYPE,
                    )
                    .withValue(ContactsContract.CommonDataKinds.Organization.COMPANY, contact.company)
                    .withValue(ContactsContract.CommonDataKinds.Organization.TITLE, contact.jobTitle)
                    .build(),
            )
        }
        if (contact.address.isNotBlank()) {
            ops.add(
                ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                    .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                    .withValue(
                        ContactsContract.Data.MIMETYPE,
                        ContactsContract.CommonDataKinds.StructuredPostal.CONTENT_ITEM_TYPE,
                    )
                    .withValue(
                        ContactsContract.CommonDataKinds.StructuredPostal.FORMATTED_ADDRESS,
                        contact.address,
                    )
                    .withValue(
                        ContactsContract.CommonDataKinds.StructuredPostal.TYPE,
                        ContactsContract.CommonDataKinds.StructuredPostal.TYPE_HOME,
                    )
                    .build(),
            )
        }
        if (contact.notes.isNotBlank()) {
            ops.add(
                ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                    .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                    .withValue(
                        ContactsContract.Data.MIMETYPE,
                        ContactsContract.CommonDataKinds.Note.CONTENT_ITEM_TYPE,
                    )
                    .withValue(ContactsContract.CommonDataKinds.Note.NOTE, contact.notes)
                    .build(),
            )
        }
        val results = runCatching {
            appContext.contentResolver.applyBatch(ContactsContract.AUTHORITY, ops)
        }.getOrNull() ?: return null
        val rawUri = results.firstOrNull()?.uri ?: return null
        val rawId = runCatching { ContentUris.parseId(rawUri) }.getOrNull() ?: return null
        val resolvedContactId = lookupContactIdForRawContact(rawId)
        return resolvedContactId?.let { "sys-$it" } ?: "raw-$rawId"
    }

    override fun updateContact(contact: ContactRecord, original: ContactRecord): Boolean {
        if (!isGranted(Manifest.permission.WRITE_CONTACTS)) return false
        if (contact.id != original.id || contact.lookupKey != original.lookupKey) return false
        val numericContactId = contact.numericContactId ?: return false
        val rawContactId = lookupRawContactIdForContact(numericContactId) ?: return false
        val ops = ArrayList<ContentProviderOperation>()
        val changes = buildMap {
            if (contact.displayName != original.displayName) {
                put(ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE, if (hasNameRow(rawContactId)) 1 else 0)
            }
            if (contact.phones != original.phones) put(ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE, original.phones.size)
            if (contact.emails != original.emails) put(ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE, original.emails.size)
            if (contact.company != original.company || contact.jobTitle != original.jobTitle) {
                put(ContactsContract.CommonDataKinds.Organization.CONTENT_ITEM_TYPE, if (original.company.isBlank() && original.jobTitle.isBlank()) 0 else 1)
            }
            if (contact.address != original.address) put(ContactsContract.CommonDataKinds.StructuredPostal.CONTENT_ITEM_TYPE, if (original.address.isBlank()) 0 else 1)
            if (contact.notes != original.notes) put(ContactsContract.CommonDataKinds.Note.CONTENT_ITEM_TYPE, if (original.notes.isBlank()) 0 else 1)
        }
        for ((mime, count) in changes) {
            ops.add(
                ContentProviderOperation.newDelete(ContactsContract.Data.CONTENT_URI)
                    .withSelection(
                        "${ContactsContract.Data.RAW_CONTACT_ID} = ? AND ${ContactsContract.Data.MIMETYPE} = ?",
                        arrayOf(rawContactId.toString(), mime),
                    )
                    .withExpectedCount(count)
                    .build(),
            )
        }
        if (contact.displayName != original.displayName) ops.add(
            ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                .withValue(ContactsContract.Data.RAW_CONTACT_ID, rawContactId)
                .withValue(
                    ContactsContract.Data.MIMETYPE,
                    ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE,
                )
                .withValue(ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME, contact.displayName)
                .build(),
        )
        for (phone in contact.phones.takeUnless { it == original.phones }.orEmpty()) {
            ops.add(
                ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                    .withValue(ContactsContract.Data.RAW_CONTACT_ID, rawContactId)
                    .withValue(
                        ContactsContract.Data.MIMETYPE,
                        ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE,
                    )
                    .withValue(ContactsContract.CommonDataKinds.Phone.NUMBER, phone.number)
                    .withValue(ContactsContract.CommonDataKinds.Phone.TYPE, phone.androidType)
                    .withValue(
                        ContactsContract.CommonDataKinds.Phone.LABEL,
                        phone.label.takeIf { phone.androidType == CommonDataKinds.Phone.TYPE_CUSTOM || it != phone.type.label },
                    )
                    .build(),
            )
        }
        for (email in contact.emails.takeUnless { it == original.emails }.orEmpty()) {
            ops.add(
                ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                    .withValue(ContactsContract.Data.RAW_CONTACT_ID, rawContactId)
                    .withValue(
                        ContactsContract.Data.MIMETYPE,
                        ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE,
                    )
                    .withValue(ContactsContract.CommonDataKinds.Email.ADDRESS, email.address)
                    .withValue(ContactsContract.CommonDataKinds.Email.TYPE, email.androidType)
                    .withValue(
                        ContactsContract.CommonDataKinds.Email.LABEL,
                        email.label.takeIf { email.androidType == CommonDataKinds.Email.TYPE_CUSTOM || it != email.type.label },
                    )
                    .build(),
            )
        }
        if (ContactsContract.CommonDataKinds.Organization.CONTENT_ITEM_TYPE in changes &&
            (contact.company.isNotBlank() || contact.jobTitle.isNotBlank())
        ) {
            ops.add(
                ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                    .withValue(ContactsContract.Data.RAW_CONTACT_ID, rawContactId)
                    .withValue(
                        ContactsContract.Data.MIMETYPE,
                        ContactsContract.CommonDataKinds.Organization.CONTENT_ITEM_TYPE,
                    )
                    .withValue(ContactsContract.CommonDataKinds.Organization.COMPANY, contact.company)
                    .withValue(ContactsContract.CommonDataKinds.Organization.TITLE, contact.jobTitle)
                    .build(),
            )
        }
        if (contact.address != original.address && contact.address.isNotBlank()) {
            ops.add(
                ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                    .withValue(ContactsContract.Data.RAW_CONTACT_ID, rawContactId)
                    .withValue(
                        ContactsContract.Data.MIMETYPE,
                        ContactsContract.CommonDataKinds.StructuredPostal.CONTENT_ITEM_TYPE,
                    )
                    .withValue(
                        ContactsContract.CommonDataKinds.StructuredPostal.FORMATTED_ADDRESS,
                        contact.address,
                    )
                    .withValue(
                        ContactsContract.CommonDataKinds.StructuredPostal.TYPE,
                        ContactsContract.CommonDataKinds.StructuredPostal.TYPE_HOME,
                    )
                    .build(),
            )
        }
        if (contact.notes != original.notes && contact.notes.isNotBlank()) {
            ops.add(
                ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                    .withValue(ContactsContract.Data.RAW_CONTACT_ID, rawContactId)
                    .withValue(
                        ContactsContract.Data.MIMETYPE,
                        ContactsContract.CommonDataKinds.Note.CONTENT_ITEM_TYPE,
                    )
                    .withValue(ContactsContract.CommonDataKinds.Note.NOTE, contact.notes)
                    .build(),
            )
        }
        if (contact.isFavorite != original.isFavorite) {
            ops.add(
                ContentProviderOperation.newUpdate(ContentUris.withAppendedId(ContactsContract.Contacts.CONTENT_URI, numericContactId))
                    .withValue(ContactsContract.Contacts.STARRED, if (contact.isFavorite) 1 else 0)
                    .withExpectedCount(1)
                    .build(),
            )
        }
        return applyToOriginal(original, ops)
    }

    override fun deleteContact(contact: ContactRecord): Boolean {
        val numericId = contact.numericContactId ?: return false
        val remove = ContentProviderOperation.newDelete(ContactsContract.RawContacts.CONTENT_URI)
            .withSelection(
                "${ContactsContract.RawContacts.CONTACT_ID} = ? AND ${ContactsContract.RawContacts.DELETED} = 0",
                arrayOf(numericId.toString()),
            )
            .withExpectedCount(1)
            .build()
        return applyToOriginal(contact, arrayListOf(remove))
    }

    override fun setFavorite(contact: ContactRecord, starred: Boolean): Boolean {
        val numericId = contact.numericContactId ?: return false
        val update = ContentProviderOperation.newUpdate(ContentUris.withAppendedId(Contacts.CONTENT_URI, numericId))
            .withValue(Contacts.STARRED, if (starred) 1 else 0)
            .withExpectedCount(1)
            .build()
        return applyToOriginal(contact, arrayListOf(update))
    }

    private fun applyToOriginal(contact: ContactRecord, ops: ArrayList<ContentProviderOperation>): Boolean {
        if (!isGranted(Manifest.permission.READ_CONTACTS) || !isGranted(Manifest.permission.WRITE_CONTACTS)) return false
        val id = contact.numericContactId ?: return false
        val key = contact.lookupKey ?: return false
        val modified = contact.modifiedAtMs ?: return false
        val expected = ContentProviderOperation.newAssertQuery(Contacts.CONTENT_URI)
            .withSelection(
                "${Contacts._ID} = ? AND ${Contacts.LOOKUP_KEY} = ? AND ${Contacts.CONTACT_LAST_UPDATED_TIMESTAMP} = ?",
                arrayOf(id.toString(), key, modified.toString()),
            )
            .withExpectedCount(1)
            .build()
        ops.add(0, expected)
        return runCatching {
            appContext.contentResolver.applyBatch(ContactsContract.AUTHORITY, ops)
            true
        }.getOrDefault(false)
    }

    fun contactContentUri(contact: ContactRecord): Uri? {
        val numericId = contact.numericContactId ?: return null
        val key = contact.lookupKey ?: return null
        return Contacts.getLookupUri(numericId, key)
    }

    private fun lookupContactIdForRawContact(rawContactId: Long): Long? {
        return runCatching {
            appContext.contentResolver.query(
                ContactsContract.RawContacts.CONTENT_URI,
                arrayOf(ContactsContract.RawContacts.CONTACT_ID),
                "${ContactsContract.RawContacts._ID} = ?",
                arrayOf(rawContactId.toString()),
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getLong(0) else null
            }
        }.getOrNull()
    }

    private fun lookupRawContactIdForContact(contactId: Long): Long? {
        return runCatching {
            appContext.contentResolver.query(
                ContactsContract.RawContacts.CONTENT_URI,
                arrayOf(ContactsContract.RawContacts._ID),
                "${ContactsContract.RawContacts.CONTACT_ID} = ? AND ${ContactsContract.RawContacts.DELETED} = 0",
                arrayOf(contactId.toString()),
                null,
            )?.use { cursor ->
                if (cursor.count == 1 && cursor.moveToFirst()) cursor.getLong(0) else null
            }
        }.getOrNull()
    }

    private fun hasNameRow(rawContactId: Long): Boolean = runCatching {
        appContext.contentResolver.query(
            Data.CONTENT_URI,
            arrayOf(Data._ID),
            "${Data.RAW_CONTACT_ID} = ? AND ${Data.MIMETYPE} = ?",
            arrayOf(rawContactId.toString(), CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE),
            null,
        )?.use { it.count > 0 }
    }.getOrNull() ?: true

    private fun readBaseContacts(): List<RawContactBaseRow> {
        val cursor = appContext.contentResolver.query(
            Contacts.CONTENT_URI,
            arrayOf(
                Contacts._ID, Contacts.LOOKUP_KEY, Contacts.DISPLAY_NAME_PRIMARY,
                Contacts.STARRED, Contacts.CONTACT_LAST_UPDATED_TIMESTAMP,
                Contacts.PHOTO_URI, Contacts.PHOTO_THUMBNAIL_URI,
            ),
            null, null, null,
        )
        return requireNotNull(cursor).use {
            buildList {
                while (it.moveToNext()) {
                    add(
                        RawContactBaseRow(
                            it.getString(0), it.getString(1), it.getString(2).orEmpty(), it.getInt(3) == 1,
                            photoUri = it.getString(5),
                            photoThumbnailUri = it.getString(6),
                            modifiedAtMs = if (it.isNull(4)) null else it.getLong(4),
                        ),
                    )
                }
            }
        }
    }

    private fun isGranted(permission: String): Boolean {
        return ContextCompat.checkSelfPermission(appContext, permission) == PackageManager.PERMISSION_GRANTED
    }
}

object ContactsActionLauncher {
    const val NATIVE_PHONE_PACKAGE = "ai.alphacompute.native.phone"
    const val NATIVE_MESSAGES_PACKAGE = "ai.alphacompute.native.messages"

    fun dialNumber(context: Context, phoneNumber: String): Boolean {
        val dialable = ContactsOrganizer.dialableNumber(phoneNumber)
        if (dialable.isEmpty()) return false
        val uri = Uri.fromParts("tel", dialable, null)
        val targeted = Intent(Intent.ACTION_DIAL, uri).apply {
            setPackage(NATIVE_PHONE_PACKAGE)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (launchIfResolvable(context, targeted)) return true
        val fallback = Intent(Intent.ACTION_DIAL, uri).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return launchIfResolvable(context, fallback)
    }

    fun messageNumber(context: Context, phoneNumber: String): Boolean {
        val dialable = ContactsOrganizer.dialableNumber(phoneNumber)
        if (dialable.isEmpty()) return false
        val uri = "smsto:${Uri.encode(dialable)}".toUri()
        val targeted = Intent(Intent.ACTION_SENDTO, uri).apply {
            setPackage(NATIVE_MESSAGES_PACKAGE)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (launchIfResolvable(context, targeted)) return true
        val fallback = Intent(Intent.ACTION_SENDTO, uri).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return launchIfResolvable(context, fallback)
    }

    fun sendEmail(context: Context, emailAddress: String): Boolean {
        val clean = emailAddress.trim()
        if (clean.isEmpty()) return false
        val intent = Intent(Intent.ACTION_SENDTO, "mailto:${Uri.encode(clean)}".toUri()).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return launchIfResolvable(context, intent)
    }

    fun shareContact(context: Context, contact: ContactRecord): Boolean {
        val text = ContactsOrganizer.formatShareText(contact)
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, contact.displayName)
            putExtra(Intent.EXTRA_TEXT, text)
        }
        return runCatching {
            val chooser = Intent.createChooser(shareIntent, "Share contact").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(chooser)
            true
        }.getOrDefault(false)
    }

    private fun launchIfResolvable(context: Context, intent: Intent): Boolean {
        return runCatching {
            if (context.packageManager.resolveActivity(intent, 0) != null) {
                context.startActivity(intent)
                true
            } else {
                false
            }
        }.getOrDefault(false)
    }
}
