package ai.alphacompute.os.settings.account

import ai.alphacompute.ipc.AlphaSuitePolicy
import ai.alphacompute.nativeapp.common.ipc.MailRevocation
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.os.settings.bridge.SettingsJson
import ai.alphacompute.os.settings.bridge.SettingsJsonValue
import ai.alphacompute.os.settings.bridge.SettingsPlatformBridge
import java.security.MessageDigest
import java.util.Locale
import kotlinx.coroutines.sync.Mutex

// spec/app/account/google.md, "Story: Disconnect a Google account"
internal class GoogleDisconnectSync(private val bridge: SettingsPlatformBridge) {
    companion object {
        val changes = Mutex()
    }

    private data class Control(val revision: Long, val paused: Boolean, val grant: String, val destination: String)

    private fun digest(value: String) = MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
        .joinToString("") { "%02x".format(Locale.ROOT, it) }

    private fun SignInAccountInfo.scope(): String? {
        if (!signedIn || credentialId.isNullOrBlank() || userId.isNullOrBlank() || organizationId.isNullOrBlank() ||
            userId.any(Char::isISOControl) || organizationId.any(Char::isISOControl)
        ) return null
        return digest("$userId\n$organizationId")
    }

    private fun GoogleAccountLink.identity() = digest(SettingsJson.obj(
        "grant" to SettingsJson.quote(grantId),
        "email" to SettingsJson.quote(email),
        "linkedAt" to SettingsJson.quote(linkedAt),
    ))

    // spec/app/calendar/link.md, "Story: Disconnect Google from Calendar without leaving sync running"
    private suspend fun control(session: ResidentSession, body: String? = null): Control? {
        if (session !== bridge.residentSession.value) return null
        val reply = bridge.agentRequest(
            session, if (body == null) "GET" else "POST", AlphaSuitePolicy.CALENDAR_SYNC, body, timeoutMs = 2_000L,
        )
        if (!reply.isSuccess || session !== bridge.residentSession.value) return null
        val root = SettingsJson.parseObject(reply.body) ?: return null
        if ("error" in root.entries || root.bool("ok") == false || root.bool("success") == false) return null
        val revision = (root.get("revision") as? SettingsJsonValue.Num)?.raw?.toLongOrNull()
            ?.takeIf { it in 0L..9_007_199_254_740_991L } ?: return null
        val destination = root.obj("destination") ?: return null
        val account = destination.str("connectorAccountId")?.takeIf { it.isNotBlank() } ?: return null
        val calendar = destination.str("providerCalendarId")?.takeIf { it.isNotBlank() } ?: return null
        val grant = destination.str("grantId")?.takeIf { it.isNotBlank() } ?: return null
        return Control(revision, root.bool("paused") ?: return null, grant, digest("${account.length}:$account$calendar"))
    }

    suspend fun pause(owner: SignInAccountInfo, link: GoogleAccountLink, current: suspend () -> Boolean) {
        if (!link.capabilitiesKnown || !link.canUseCalendar) return
        val scope = owner.scope() ?: return
        val session = bridge.residentSession.value?.takeIf { it.ownerScope == scope } ?: return
        val before = control(session) ?: return
        if (before.paused || before.grant != link.grantId || !current()) return
        val after = control(session, AlphaSuitePolicy.calendarSyncBody(true, before.revision)) ?: return
        if (!after.paused || after.revision <= before.revision || after.grant != before.grant ||
            after.destination != before.destination
        ) return
        bridge.keepCalendarPause(digest("$scope:${owner.credentialId}"),
            "${link.identity()}:${after.destination}:${after.revision}")
    }

    suspend fun reconcile(
        owner: SignInAccountInfo,
        links: List<GoogleAccountLink>,
        leaving: GoogleAccountLink? = null,
        current: suspend () -> Boolean,
    ) {
        val scope = owner.scope() ?: return
        if (links.any { !it.capabilitiesKnown }) return
        val readable = links.filter { it.canReadMail }.mapTo(mutableSetOf()) {
            MailRevocation.link(scope, it.grantId, it.linkedAt, it.email)
        }
        bridge.reconcileMail(scope, readable, current)
        val key = digest("$scope:${owner.credentialId}")
        val receipt = bridge.calendarPause(key)?.split(':')?.takeIf { it.size == 3 } ?: return
        if (!current()) return
        val link = links.singleOrNull { it.identity() == receipt[0] }
        if (link != null && link == leaving) return
        if (link == null || "google.calendar.write" !in link.capabilities) {
            bridge.keepCalendarPause(key, null)
            return
        }
        val session = bridge.residentSession.value?.takeIf { it.ownerScope == scope } ?: return
        val before = control(session) ?: return
        if (!before.paused || before.grant != link.grantId || before.destination != receipt[1] ||
            before.revision.toString() != receipt[2]
        ) {
            bridge.keepCalendarPause(key, null)
            return
        }
        if (!current()) return
        val after = control(session, AlphaSuitePolicy.calendarSyncBody(false, before.revision)) ?: return
        if (!after.paused && after.revision > before.revision && after.grant == before.grant &&
            after.destination == before.destination
        ) bridge.keepCalendarPause(key, null)
    }
}
