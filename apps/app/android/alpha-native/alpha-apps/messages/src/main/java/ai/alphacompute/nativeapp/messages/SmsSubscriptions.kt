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

internal data class SmsLine(val id: Int, val label: String)

internal data class SmsLines(val active: List<SmsLine>, val default: Int?, val hasAccess: Boolean) {
    fun selected(id: Int?): SmsLine? {
        if (id != null) return active.singleOrNull { it.id == id }
        if (default == null || default < 0 || default == Int.MAX_VALUE) return null
        return active.singleOrNull { it.id == default }
            ?: if (active.isEmpty()) SmsLine(default, "Default SIM") else null
    }
}

internal object SmsSubscriptions {
    fun read(context: Context): SmsLines {
        val default = SubscriptionManager.getDefaultSmsSubscriptionId().takeIf(SubscriptionManager::isValidSubscriptionId)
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
        if (!SubscriptionManager.isValidSubscriptionId(subscription) ||
            context.checkSelfPermission(Manifest.permission.READ_SMS) != PackageManager.PERMISSION_GRANTED
        ) return null
        return runCatching {
            context.getSystemService(TelephonyManager::class.java)?.createForSubscriptionId(subscription)?.line1Number
        }.getOrNull()?.let(SmsSendGate::destination)
    }

    fun callClear(context: Context): Boolean = runCatching {
        val audio = context.getSystemService(AudioManager::class.java) ?: return false
        if (audio.mode != AudioManager.MODE_NORMAL) return false
        if (context.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) true
        else context.getSystemService(TelecomManager::class.java)?.isInCall == false
    }.getOrDefault(false)

    @Suppress("DEPRECATION")
    fun manager(context: Context, id: Int): SmsManager {
        check(SubscriptionManager.isValidSubscriptionId(id))
        return if (Build.VERSION.SDK_INT >= 31) {
            requireNotNull(context.getSystemService(SmsManager::class.java)).createForSubscriptionId(id)
        } else {
            SmsManager.getSmsManagerForSubscriptionId(id)
        }
    }
}
