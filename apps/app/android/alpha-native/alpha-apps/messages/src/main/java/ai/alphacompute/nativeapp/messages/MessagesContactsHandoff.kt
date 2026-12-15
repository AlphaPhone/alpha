package ai.alphacompute.nativeapp.messages

import android.Manifest
import android.app.Activity
import android.content.ContentUris
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import android.widget.Toast
import androidx.core.content.ContextCompat

internal const val NATIVE_CONTACTS_PACKAGE = "ai.alphacompute.native.contacts"
internal const val EXTRA_FINISH_ON_SAVE_COMPLETED = "finishActivityOnSaveCompleted"

internal data class ResolvedContactMatch(
    val contactId: Long,
    val lookupKey: String?,
    val displayName: String?,
)

internal enum class ContactHandoffAction {
    VIEW_EXISTING,
    INSERT_NEW,
    SHOW_OR_CREATE,
}

internal data class ContactHandoffPlan(
    val action: ContactHandoffAction,
    val contactId: Long? = null,
    val lookupKey: String? = null,
    val phoneNumber: String,
)

// spec/app/messages/index.md, "The title of a conversation with one person opens them in Contacts, and a group's lists its people"
internal fun conversationRecipients(phoneNumber: String): List<String> {
    CarrierSend.recipients(phoneNumber)?.let { return it }
    return phoneNumber.split(',', ';')
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.equals("Unknown", ignoreCase = true) }
        .distinct()
}

// spec/app/messages/index.md, "pure def isShortCode(digits: int): bool = digits <= 6"
internal fun isShortCodeNumber(phoneNumber: String): Boolean {
    val digits = phoneNumber.count(Char::isDigit)
    return digits in 1..6
}

internal fun planContactHandoff(
    phoneNumber: String,
    hasReadContacts: Boolean,
    match: ResolvedContactMatch?,
): ContactHandoffPlan? {
    val clean = phoneNumber.trim()
    if (clean.isEmpty() || clean.equals("Unknown", ignoreCase = true)) return null
    if (hasReadContacts && match != null && match.contactId > 0L) {
        return ContactHandoffPlan(
            action = ContactHandoffAction.VIEW_EXISTING,
            contactId = match.contactId,
            lookupKey = match.lookupKey?.trim()?.takeIf { it.isNotEmpty() },
            phoneNumber = clean,
        )
    }
    if (hasReadContacts) {
        return ContactHandoffPlan(
            action = ContactHandoffAction.INSERT_NEW,
            phoneNumber = clean,
        )
    }
    return ContactHandoffPlan(
        action = ContactHandoffAction.SHOW_OR_CREATE,
        phoneNumber = clean,
    )
}

internal fun formatThreadSubtitle(
    transport: MessageTransportKind,
    senderName: String,
    phoneNumber: String,
    recipientCount: Int,
    hasPictures: Boolean,
    offerAddContact: Boolean,
): String {
    if (recipientCount > 1) return "MMS · $recipientCount people"
    if (transport == MessageTransportKind.RCS) {
        return if (offerAddContact) "RCS · Add contact" else "RCS - End-to-end encrypted"
    }
    val mode = if (hasPictures) "MMS" else "SMS"
    if (!offerAddContact) return "$mode · $phoneNumber"
    val titleShowsNumber = senderName.trim() == phoneNumber.trim() || SmsSendGate.sameRecipient(senderName, phoneNumber)
    return if (titleShowsNumber) "$mode · Add contact" else "$mode · $phoneNumber · Add contact"
}

internal fun lookupContactByPhone(context: Context, phoneNumber: String): ResolvedContactMatch? {
    val clean = phoneNumber.trim()
    if (clean.isEmpty()) return null
    if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
        return null
    }
    return runCatching {
        val uri = Uri.withAppendedPath(
            ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
            Uri.encode(clean),
        )
        context.contentResolver.query(
            uri,
            arrayOf(
                ContactsContract.PhoneLookup.CONTACT_ID,
                ContactsContract.PhoneLookup.LOOKUP_KEY,
                ContactsContract.PhoneLookup.DISPLAY_NAME,
            ),
            null,
            null,
            null,
        )?.use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            val id = cursor.getLong(0)
            if (id <= 0L) return@use null
            ResolvedContactMatch(
                contactId = id,
                lookupKey = cursor.getString(1)?.takeIf { it.isNotBlank() },
                displayName = cursor.getString(2)?.takeIf { it.isNotBlank() },
            )
        }
    }.getOrNull()
}

internal fun openPersonInContacts(
    context: Context,
    phoneNumber: String,
    preResolved: ResolvedContactMatch? = null,
    lookupAlreadyDone: Boolean = false,
): Boolean {
    val hasRead = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) ==
        PackageManager.PERMISSION_GRANTED
    val match = if (lookupAlreadyDone) preResolved else lookupContactByPhone(context, phoneNumber)
    val plan = planContactHandoff(phoneNumber, hasRead, match) ?: return false

    val candidates = buildList {
        when (plan.action) {
            ContactHandoffAction.VIEW_EXISTING -> {
                val id = plan.contactId ?: return false
                val contactUri = plan.lookupKey?.let { ContactsContract.Contacts.getLookupUri(id, it) }
                    ?: ContentUris.withAppendedId(ContactsContract.Contacts.CONTENT_URI, id)
                add(
                    Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(contactUri, ContactsContract.Contacts.CONTENT_ITEM_TYPE)
                        putExtra(EXTRA_FINISH_ON_SAVE_COMPLETED, true)
                    },
                )
            }
            ContactHandoffAction.INSERT_NEW -> {
                add(
                    Intent(Intent.ACTION_INSERT).apply {
                        type = ContactsContract.Contacts.CONTENT_TYPE
                        putExtra(ContactsContract.Intents.Insert.PHONE, plan.phoneNumber)
                        putExtra(EXTRA_FINISH_ON_SAVE_COMPLETED, true)
                    },
                )
            }
            ContactHandoffAction.SHOW_OR_CREATE -> {
                add(
                    Intent(
                        ContactsContract.Intents.SHOW_OR_CREATE_CONTACT,
                        Uri.fromParts("tel", plan.phoneNumber, null),
                    ).apply {
                        putExtra(EXTRA_FINISH_ON_SAVE_COMPLETED, true)
                    },
                )
                add(
                    Intent(Intent.ACTION_INSERT).apply {
                        type = ContactsContract.Contacts.CONTENT_TYPE
                        putExtra(ContactsContract.Intents.Insert.PHONE, plan.phoneNumber)
                        putExtra(EXTRA_FINISH_ON_SAVE_COMPLETED, true)
                    },
                )
            }
        }
    }

    val trustNativeContacts = runCatching {
        context.packageManager.checkSignatures(context.packageName, NATIVE_CONTACTS_PACKAGE) ==
            PackageManager.SIGNATURE_MATCH
    }.getOrDefault(false)
    val activity = context.findActivity()
    val launchHost: Context = activity ?: context

    for (base in candidates) {
        if (trustNativeContacts) {
            val targeted = Intent(base).setPackage(NATIVE_CONTACTS_PACKAGE)
            if (launchContactIntent(launchHost, targeted, newTask = activity == null)) return true
        }
        if (launchContactIntent(launchHost, Intent(base), newTask = activity == null)) return true
    }

    Toast.makeText(context, "Contacts is unavailable", Toast.LENGTH_SHORT).show()
    return false
}

private fun launchContactIntent(context: Context, intent: Intent, newTask: Boolean): Boolean {
    if (newTask) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    return runCatching {
        if (context.packageManager.resolveActivity(intent, 0) != null) {
            context.startActivity(intent)
            true
        } else {
            false
        }
    }.getOrDefault(false)
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
