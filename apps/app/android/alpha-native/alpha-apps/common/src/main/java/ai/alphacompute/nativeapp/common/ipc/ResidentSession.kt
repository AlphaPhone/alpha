package ai.alphacompute.nativeapp.common.ipc

import ai.alphacompute.ipc.HostedInference
import ai.alphacompute.ipc.IAlphaAgentBroker
import ai.alphacompute.ipc.IAlphaEventCallback
import android.os.IBinder
import android.os.RemoteException
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject

/** Stable cache scope, with a new session identity on every change of owner, epoch or binding. */
class ResidentSession private constructor(
    val ownerScope: String,
    val epoch: Long,
    val signalLoopback: Boolean,
    val assistantDraftVisit: String?,
    val calendarDeviceOnly: Boolean,
) {
    private val provider = MutableStateFlow<HostedInference?>(null)
    val inferenceProvider = provider.asStateFlow()
    private val calendarRevision = MutableStateFlow(0L)
    val calendarCompletionRevision = calendarRevision.asStateFlow()

    companion object {
        private val ownerPattern = Regex("[0-9a-f]{64}")
        internal val unavailable: StateFlow<ResidentSession?> = MutableStateFlow(null)

        fun read(status: String?, previous: ResidentSession? = null): ResidentSession? {
            val json = status?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return null
            if (json.opt("state") != "running") return null
            val owner = json.opt("ownerScope") as? String ?: return null
            val epoch = when (val number = json.opt("epoch")) {
                is Long -> number
                is Int -> number.toLong()
                else -> return null
            }
            if (epoch <= 0L || !ownerPattern.matches(owner)) return null
            val loopback = json.opt("signalBackend") == "android-loopback"
            val draftVisit = (json.opt("assistantDraftVisit") as? String)?.takeIf(ownerPattern::matches)
            val calendarDeviceOnly = json.opt("calendarDeviceOnly") == true
            val session = if (previous?.ownerScope == owner && previous.epoch == epoch &&
                previous.signalLoopback == loopback && previous.assistantDraftVisit == draftVisit &&
                previous.calendarDeviceOnly == calendarDeviceOnly
            ) {
                previous
            } else {
                ResidentSession(owner, epoch, loopback, draftVisit, calendarDeviceOnly)
            }
            session.provider.value = HostedInference.fromId(json.opt("inferenceProvider") as? String)
            val revision = json.opt("calendarCompletionRevision")
            if (revision is Long || revision is Int) {
                (revision as Number).toLong().takeIf { it > 0 }?.let { session.calendarRevision.value = it }
            }
            return session
        }
    }
}

/** Observes the signed broker's status on an existing client binding. */
class ResidentSessions {
    // spec/app/assistant/attachments.md, "Story: Choose files to attach"
    class FirstOwner internal constructor() {
        private var scope: String? = null
        @Volatile private var first: ResidentSession? = null
        private val ended = CompletableDeferred<Unit>()
        internal val retired get() = ended.isCompleted
        internal suspend fun awaitRetirement() = ended.await()

        internal fun observe(running: ResidentSession?, startingScope: String?) {
            if (retired) return
            val next = running?.ownerScope ?: startingScope
            if (next == null || scope != null && scope != next || first != null && running !== first) {
                retire()
                return
            }
            scope = next
            first = running
        }

        internal fun retire() {
            ended.complete(Unit)
            first = null
        }

        internal fun admits(owner: ResidentSession) = !retired && first === owner
    }

    val firstOwner = FirstOwner()
    private val current = MutableStateFlow<ResidentSession?>(null)
    val session = current.asStateFlow()
    private val alerts = MutableStateFlow<AlertSession?>(null)
    val alertSession = alerts.asStateFlow()
    private val requiresSignIn = MutableStateFlow(false)
    val signInRequired = requiresSignIn.asStateFlow()
    // spec/app/account/index.md, "Only the owner can start the agent from Account when a retry needs their decision"
    private val startReview = MutableStateFlow<String?>(null)
    val agentStartReview = startReview.asStateFlow()
    private var observer: Job? = null
    private var active: String? = null
    private var sequence = 0L

    @Synchronized
    fun bind(service: IBinder?) {
        if (sequence > 0L) firstOwner.retire()
        active = null
        observer?.cancel()
        requiresSignIn.value = false
        startReview.value = null
        current.value = null
        alerts.value = null
        sequence = 0L
        if (service == null) return
        val id = UUID.randomUUID().toString()
        active = id
        observer = CoroutineScope(Dispatchers.IO).launch {
            val broker = IAlphaAgentBroker.Stub.asInterface(service) ?: return@launch
            val callback = object : IAlphaEventCallback.Stub() {
                override fun onEvent(subId: String, index: Long, eventJson: String?) {
                    if (id == subId) update(id, index, eventJson)
                }

                override fun onEnd(subId: String, kind: String?, failCode: String?) {
                    if (id == subId) update(id, Long.MAX_VALUE, null)
                }
            }
            try {
                broker.subscribeEvents(id, "status", "", callback)
                awaitCancellation()
            } catch (_: RemoteException) {
                update(id, Long.MAX_VALUE, null)
            } catch (_: SecurityException) {
                update(id, Long.MAX_VALUE, null)
            } finally {
                runCatching { broker.unsubscribeEvents(id) }
            }
        }
    }

    @Synchronized
    private fun update(id: String, index: Long, status: String?) {
        if (id != active || index <= sequence) return
        sequence = index
        // Display only. A fresh event replaces the hint even when both session reads are null.
        val next = ResidentSession.read(status, current.value)
        val raw = if (next == null && status != null) runCatching { JSONObject(status) }.getOrNull() else null
        requiresSignIn.value = raw != null && raw.opt("signInRequired") == true &&
            raw.opt("available") == true && !raw.has("ownerScope") &&
            ((raw.opt("state") == "stopped" && !raw.has("failure")) ||
                (raw.opt("state") == "failed" && raw.opt("failure") == "credential"))
        val custody = AlertSession.read(status, next)
        firstOwner.observe(next, custody?.ownerScope?.takeIf { raw?.opt("state") == "starting" })
        current.value = next
        startReview.value = (raw?.opt("agentStartReview") as? String)?.takeIf { it.isNotBlank() }
        alerts.value = custody
    }
}
