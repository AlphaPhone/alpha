package ai.alphacompute.nativeapp.messages

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import android.telecom.TelecomManager
import android.telephony.SmsManager
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager

// spec/app/messages/composer.md, "An addressed send names the exact number, text and SIM before it can send"
// Android's default-subscription marker is not a line. It could resolve to a different SIM on the next call.
internal fun Int.isConcreteSmsLine(): Boolean = this in 0 until Int.MAX_VALUE

internal data class SmsLine(val id: Int, val label: String)

internal data class SmsLines(val active: List<SmsLine>, val default: Int?, val hasAccess: Boolean) {
    fun selected(id: Int?): SmsLine? {
        val selected = (id ?: default)?.takeIf { it.isConcreteSmsLine() } ?: return null
        return active.singleOrNull { it.id == selected }
            ?: if (id == null && active.isEmpty()) SmsLine(selected, "Default SIM") else null
    }
}

internal inline fun confirmedReceivingNumber(
    subscription: Int,
    slot: (Int) -> Int?,
    readNumber: (Int) -> String?,
): String? {
    if (!subscription.isConcreteSmsLine()) return null
    val before = slot(subscription)?.takeIf { it >= 0 } ?: return null
    val number = readNumber(subscription)?.let(SmsSendGate::destination) ?: return null
    return number.takeIf { slot(subscription) == before }
}

internal object SmsSubscriptions {
    fun read(context: Context): SmsLines {
        val default = SubscriptionManager.getDefaultSmsSubscriptionId().takeIf { it.isConcreteSmsLine() }
        val hasAccess = context.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED
        val lines = if (!hasAccess) emptyList() else runCatching {
            context.getSystemService(SubscriptionManager::class.java)?.activeSubscriptionInfoList.orEmpty().map {
                SmsLine(it.subscriptionId, "SIM ${it.simSlotIndex + 1} · ${it.displayName}")
            }
        }.getOrDefault(emptyList())
        return SmsLines(lines, default, hasAccess)
    }

    @Suppress("DEPRECATION")
    fun ownNumber(context: Context, subscription: Int): String? {
        if (context.checkSelfPermission(Manifest.permission.READ_SMS) != PackageManager.PERMISSION_GRANTED ||
            context.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED
        ) return null
        return runCatching {
            val subscriptions = context.getSystemService(SubscriptionManager::class.java) ?: return null
            confirmedReceivingNumber(
                subscription,
                slot = { id -> subscriptions.getActiveSubscriptionInfo(id)?.takeIf { it.subscriptionId == id }?.simSlotIndex },
                readNumber = { id -> context.getSystemService(TelephonyManager::class.java)?.createForSubscriptionId(id)?.line1Number },
            )
        }.getOrNull()
    }

    fun callClear(context: Context): Boolean = runCatching {
        val audio = context.getSystemService(AudioManager::class.java) ?: return false
        if (audio.mode != AudioManager.MODE_NORMAL) return false
        if (context.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) true
        else context.getSystemService(TelecomManager::class.java)?.isInCall == false
    }.getOrDefault(false)

    @Suppress("DEPRECATION")
    fun manager(context: Context, id: Int): SmsManager {
        check(id.isConcreteSmsLine())
        return if (Build.VERSION.SDK_INT >= 31) {
            requireNotNull(context.getSystemService(SmsManager::class.java)).createForSubscriptionId(id)
        } else {
            SmsManager.getSmsManagerForSubscriptionId(id)
        }
    }
}
