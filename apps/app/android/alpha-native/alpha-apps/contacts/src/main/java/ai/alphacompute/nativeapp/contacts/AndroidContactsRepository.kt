package ai.alphacompute.nativeapp.contacts

import android.Manifest
import android.content.ContentProviderOperation
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import androidx.core.content.ContextCompat
import java.util.Locale

data class RawContactBaseRow(
    val contactId: String,
    val lookupKey: String?,
    val displayName: String,
    val starred: Boolean,
    val photoUri: String? = null,
    val photoThumbnailUri: String? = null,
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
            val digits = ContactsOrganizer.digitsOnly(formatted)
            val alreadyPresent = list.any {
                it.number == formatted || (digits.isNotEmpty() && ContactsOrganizer.digitsOnly(it.number) == digits)
            }
            if (!alreadyPresent) {
                list += ContactPhone(
                    number = formatted,
                    label = mapPhoneLabel(row.phoneType, row.customLabel),
                    type = PhoneKind.fromAndroidType(row.phoneType),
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
    fun deleteContact(contactId: String): Boolean
    fun setFavorite(contactId: String, starred: Boolean): Boolean
    fun contactContentUri(contactId: String): Uri? = null
}

class NoOpContactsSystemProvider : ContactsSystemProvider {
    override fun permissionsSnapshot(): ContactsPermissionsSnapshot = ContactsPermissionsSnapshot()
    override fun readContacts(): List<ContactRecord>? = null
    override fun insertContact(contact: ContactRecord): String? = null
    override fun updateContact(contact: ContactRecord, original: ContactRecord): Boolean = false
    override fun deleteContact(contactId: String): Boolean = false
    override fun setFavorite(contactId: String, starred: Boolean): Boolean = false
}

class AndroidContactsSystemProvider(context: Context) : ContactsSystemProvider {
    private val appContext = context.applicationContext

    override fun permissionsSnapshot(): ContactsPermissionsSnapshot = ContactsPermissionsSnapshot(
        readContacts = isGranted(Manifest.permission.READ_CONTACTS),
        writeContacts = isGranted(Manifest.permission.WRITE_CONTACTS),
    )

    override fun readContacts(): List<ContactRecord>? {
        if (!isGranted(Manifest.permission.READ_CONTACTS)) return null
        val baseRows = readBaseContacts()
        val phoneRows = readPhoneRows()
        val emailRows = readEmailRows()
        val orgRows = readOrgRows()
        val notes = readNotesByContactId()
        val addresses = readAddressesByContactId()
        return ContactsProviderMappers.assembleContacts(
            baseRows = baseRows,
            phoneRows = phoneRows,
            emailRows = emailRows,
            orgRows = orgRows,
            notesByContactId = notes,
            addressesByContactId = addresses,
        )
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
        val numericContactId = contact.numericContactId ?: return false
        val rawContactId = lookupRawContactIdForContact(numericContactId) ?: return false
        val ops = ArrayList<ContentProviderOperation>()
        val changes = buildMap {
            if (contact.displayName != original.displayName) put(ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE, 1)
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
                    .withValue(ContactsContract.CommonDataKinds.Phone.TYPE, if (phone.label == phone.type.label) phone.type.androidType else 0)
                    .withValue(ContactsContract.CommonDataKinds.Phone.LABEL, phone.label.takeUnless { it == phone.type.label })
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
                    .withValue(ContactsContract.CommonDataKinds.Email.TYPE, if (email.label == email.type.label) email.type.androidType else 0)
                    .withValue(ContactsContract.CommonDataKinds.Email.LABEL, email.label.takeUnless { it == email.type.label })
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
        if (ops.isEmpty()) return true
        return runCatching {
            appContext.contentResolver.applyBatch(ContactsContract.AUTHORITY, ops)
            true
        }.getOrDefault(false)
    }

    override fun deleteContact(contactId: String): Boolean {
        if (!isGranted(Manifest.permission.WRITE_CONTACTS)) return false
        val numericId = contactId.removePrefix("sys-").toLongOrNull() ?: return false
        return runCatching {
            appContext.contentResolver.delete(
                ContactsContract.RawContacts.CONTENT_URI,
                "${ContactsContract.RawContacts.CONTACT_ID} = ?",
                arrayOf(numericId.toString()),
            ) > 0
        }.getOrDefault(false)
    }

    override fun setFavorite(contactId: String, starred: Boolean): Boolean {
        if (!isGranted(Manifest.permission.WRITE_CONTACTS)) return false
        val numericId = contactId.removePrefix("sys-").toLongOrNull() ?: return false
        val uri = ContentUris.withAppendedId(ContactsContract.Contacts.CONTENT_URI, numericId)
        val values = ContentValues().apply {
            put(ContactsContract.Contacts.STARRED, if (starred) 1 else 0)
        }
        return runCatching {
            appContext.contentResolver.update(uri, values, null, null) > 0
        }.getOrDefault(false)
    }

    override fun contactContentUri(contactId: String): Uri? {
        val numericId = contactId.removePrefix("sys-").toLongOrNull() ?: return null
        return ContentUris.withAppendedId(ContactsContract.Contacts.CONTENT_URI, numericId)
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

    private fun readBaseContacts(): List<RawContactBaseRow> {
        val rows = mutableListOf<RawContactBaseRow>()
        val projection = arrayOf(
            ContactsContract.Contacts._ID,
            ContactsContract.Contacts.LOOKUP_KEY,
            ContactsContract.Contacts.DISPLAY_NAME_PRIMARY,
            ContactsContract.Contacts.STARRED,
            ContactsContract.Contacts.PHOTO_URI,
            ContactsContract.Contacts.PHOTO_THUMBNAIL_URI,
        )
        runCatching {
            appContext.contentResolver.query(
                ContactsContract.Contacts.CONTENT_URI,
                projection,
                null,
                null,
                "${ContactsContract.Contacts.DISPLAY_NAME_PRIMARY} ASC",
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndex(ContactsContract.Contacts._ID)
                val lookupIdx = cursor.getColumnIndex(ContactsContract.Contacts.LOOKUP_KEY)
                val nameIdx = cursor.getColumnIndex(ContactsContract.Contacts.DISPLAY_NAME_PRIMARY)
                val starredIdx = cursor.getColumnIndex(ContactsContract.Contacts.STARRED)
                val photoIdx = cursor.getColumnIndex(ContactsContract.Contacts.PHOTO_URI)
                val thumbIdx = cursor.getColumnIndex(ContactsContract.Contacts.PHOTO_THUMBNAIL_URI)
                while (cursor.moveToNext()) {
                    val id = if (idIdx >= 0) cursor.getString(idIdx).orEmpty() else ""
                    val lookup = if (lookupIdx >= 0) cursor.getString(lookupIdx) else null
                    val name = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty() else ""
                    val starred = starredIdx >= 0 && cursor.getInt(starredIdx) == 1
                    val photoUri = if (photoIdx >= 0) cursor.getString(photoIdx) else null
                    val thumbUri = if (thumbIdx >= 0) cursor.getString(thumbIdx) else null
                    rows += RawContactBaseRow(id, lookup, name, starred, photoUri, thumbUri)
                }
            }
        }
        return rows
    }

    private fun readPhoneRows(): List<RawContactPhoneRow> {
        val rows = mutableListOf<RawContactPhoneRow>()
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
            ContactsContract.CommonDataKinds.Phone.NUMBER,
            ContactsContract.CommonDataKinds.Phone.TYPE,
            ContactsContract.CommonDataKinds.Phone.LABEL,
        )
        runCatching {
            appContext.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                projection,
                null,
                null,
                null,
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.CONTACT_ID)
                val numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                val typeIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.TYPE)
                val labelIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.LABEL)
                while (cursor.moveToNext()) {
                    val id = if (idIdx >= 0) cursor.getString(idIdx).orEmpty() else ""
                    val number = if (numIdx >= 0) cursor.getString(numIdx).orEmpty() else ""
                    val type = if (typeIdx >= 0) cursor.getInt(typeIdx) else ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE
                    val label = if (labelIdx >= 0) cursor.getString(labelIdx) else null
                    if (id.isNotEmpty() && number.isNotBlank()) {
                        rows += RawContactPhoneRow(id, number, type, label)
                    }
                }
            }
        }
        return rows
    }

    private fun readEmailRows(): List<RawContactEmailRow> {
        val rows = mutableListOf<RawContactEmailRow>()
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Email.CONTACT_ID,
            ContactsContract.CommonDataKinds.Email.ADDRESS,
            ContactsContract.CommonDataKinds.Email.TYPE,
            ContactsContract.CommonDataKinds.Email.LABEL,
        )
        runCatching {
            appContext.contentResolver.query(
                ContactsContract.CommonDataKinds.Email.CONTENT_URI,
                projection,
                null,
                null,
                null,
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Email.CONTACT_ID)
                val addrIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Email.ADDRESS)
                val typeIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Email.TYPE)
                val labelIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Email.LABEL)
                while (cursor.moveToNext()) {
                    val id = if (idIdx >= 0) cursor.getString(idIdx).orEmpty() else ""
                    val addr = if (addrIdx >= 0) cursor.getString(addrIdx).orEmpty() else ""
                    val type = if (typeIdx >= 0) cursor.getInt(typeIdx) else ContactsContract.CommonDataKinds.Email.TYPE_HOME
                    val label = if (labelIdx >= 0) cursor.getString(labelIdx) else null
                    if (id.isNotEmpty() && addr.isNotBlank()) {
                        rows += RawContactEmailRow(id, addr, type, label)
                    }
                }
            }
        }
        return rows
    }

    private fun readOrgRows(): List<RawContactOrgRow> {
        val rows = mutableListOf<RawContactOrgRow>()
        runCatching {
            appContext.contentResolver.query(
                ContactsContract.Data.CONTENT_URI,
                arrayOf(
                    ContactsContract.Data.CONTACT_ID,
                    ContactsContract.CommonDataKinds.Organization.COMPANY,
                    ContactsContract.CommonDataKinds.Organization.TITLE,
                ),
                "${ContactsContract.Data.MIMETYPE} = ?",
                arrayOf(ContactsContract.CommonDataKinds.Organization.CONTENT_ITEM_TYPE),
                null,
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndex(ContactsContract.Data.CONTACT_ID)
                val compIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Organization.COMPANY)
                val titleIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Organization.TITLE)
                while (cursor.moveToNext()) {
                    val id = if (idIdx >= 0) cursor.getString(idIdx).orEmpty() else ""
                    val comp = if (compIdx >= 0) cursor.getString(compIdx) else null
                    val title = if (titleIdx >= 0) cursor.getString(titleIdx) else null
                    if (id.isNotEmpty() && (!comp.isNullOrBlank() || !title.isNullOrBlank())) {
                        rows += RawContactOrgRow(id, comp, title)
                    }
                }
            }
        }
        return rows
    }

    private fun readNotesByContactId(): Map<String, String> {
        val notes = HashMap<String, String>()
        runCatching {
            appContext.contentResolver.query(
                ContactsContract.Data.CONTENT_URI,
                arrayOf(
                    ContactsContract.Data.CONTACT_ID,
                    ContactsContract.CommonDataKinds.Note.NOTE,
                ),
                "${ContactsContract.Data.MIMETYPE} = ?",
                arrayOf(ContactsContract.CommonDataKinds.Note.CONTENT_ITEM_TYPE),
                null,
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndex(ContactsContract.Data.CONTACT_ID)
                val noteIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Note.NOTE)
                while (cursor.moveToNext()) {
                    val id = if (idIdx >= 0) cursor.getString(idIdx).orEmpty() else ""
                    val text = if (noteIdx >= 0) cursor.getString(noteIdx)?.trim() else null
                    if (id.isNotEmpty() && !text.isNullOrEmpty() && !notes.containsKey(id)) {
                        notes[id] = text
                    }
                }
            }
        }
        return notes
    }

    private fun readAddressesByContactId(): Map<String, String> {
        val addresses = HashMap<String, String>()
        runCatching {
            appContext.contentResolver.query(
                ContactsContract.CommonDataKinds.StructuredPostal.CONTENT_URI,
                arrayOf(
                    ContactsContract.CommonDataKinds.StructuredPostal.CONTACT_ID,
                    ContactsContract.CommonDataKinds.StructuredPostal.FORMATTED_ADDRESS,
                ),
                null,
                null,
                null,
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.StructuredPostal.CONTACT_ID)
                val addrIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.StructuredPostal.FORMATTED_ADDRESS)
                while (cursor.moveToNext()) {
                    val id = if (idIdx >= 0) cursor.getString(idIdx).orEmpty() else ""
                    val text = if (addrIdx >= 0) cursor.getString(addrIdx)?.trim() else null
                    if (id.isNotEmpty() && !text.isNullOrEmpty() && !addresses.containsKey(id)) {
                        addresses[id] = text
                    }
                }
            }
        }
        return addresses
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
        val uri = Uri.parse("smsto:${Uri.encode(dialable)}")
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
        val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:${Uri.encode(clean)}")).apply {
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
