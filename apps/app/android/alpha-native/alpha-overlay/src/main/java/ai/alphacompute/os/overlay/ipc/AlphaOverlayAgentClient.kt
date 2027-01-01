package ai.alphacompute.os.overlay.ipc

import ai.alphacompute.nativeapp.common.ipc.AlphaBinderContract
import ai.alphacompute.nativeapp.common.ipc.AlphaCrossAppIntents
import ai.alphacompute.nativeapp.common.ipc.AlphaShareChoices
import ai.alphacompute.ipc.IAlphaAgentBroker
import ai.alphacompute.nativeapp.common.ipc.CalendarCompletion
import ai.alphacompute.nativeapp.common.ipc.CalendarOrigin
import ai.alphacompute.nativeapp.common.ipc.ChatTurnTickets
import ai.alphacompute.nativeapp.common.ipc.pullCalendarCompletion
import ai.alphacompute.nativeapp.common.ipc.NotificationDigestPolicy
import ai.alphacompute.nativeapp.common.ipc.ReviewedEmailTurn
import ai.alphacompute.os.overlay.model.ActiveAppContext
import ai.alphacompute.os.overlay.model.AssistSheetReducer.SubmissionOrigin
import ai.alphacompute.os.overlay.model.SeeScreenPreferenceSync
import ai.alphacompute.ipc.AlphaIpcContract
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.nativeapp.common.ipc.ResidentSessions
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.DeadObjectException
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Transport seam for live Ask Alpha conversation requests to Alpha Core. */
interface OverlayChatTransport {
    suspend fun sendChat(
        prompt: String,
        activeContext: ActiveAppContext? = null,
        sharedAttachments: List<String> = emptyList(),
        nextSnapId: Int = 1,
        timeoutMs: Long = AlphaOverlayBrokerProtocol.CHAT_TIMEOUT_MS,
    ): AlphaOverlayBrokerProtocol.BrokerChatOutcome

    suspend fun sendChat(
        prompt: String,
        activeContext: ActiveAppContext? = null,
        sharedAttachments: List<String> = emptyList(),
        images: List<AlphaOverlayBrokerProtocol.OverlayImageAttachment>,
        nextSnapId: Int = 1,
        timeoutMs: Long = AlphaOverlayBrokerProtocol.CHAT_TIMEOUT_MS,
    ): AlphaOverlayBrokerProtocol.BrokerChatOutcome = sendChat(
        prompt = prompt,
        activeContext = activeContext,
        sharedAttachments = sharedAttachments,
        nextSnapId = nextSnapId,
        timeoutMs = timeoutMs,
    )
}

/** Transport seam for live Phone Use HUD control state and notification digest reads. */
interface OverlayHudTransport {
    suspend fun fetchControlState(
        timeoutMs: Long = AlphaOverlayBrokerProtocol.DEFAULT_TIMEOUT_MS,
    ): AlphaOverlayBrokerProtocol.BrokerControlSnapshot?

    suspend fun sendControlStop(
        reason: String = AlphaOverlayBrokerProtocol.DEFAULT_STOP_REASON,
        timeoutMs: Long = AlphaOverlayBrokerProtocol.DEFAULT_TIMEOUT_MS,
    ): AlphaOverlayBrokerProtocol.BrokerControlActionOutcome

    suspend fun sendControlResume(
        takeoverId: String,
        timeoutMs: Long = AlphaOverlayBrokerProtocol.DEFAULT_TIMEOUT_MS,
    ): AlphaOverlayBrokerProtocol.BrokerControlActionOutcome

    suspend fun fetchNotificationsFeed(
        limit: Int = AlphaOverlayBrokerProtocol.DEFAULT_NOTIFICATIONS_LIMIT,
        timeoutMs: Long = AlphaOverlayBrokerProtocol.DEFAULT_TIMEOUT_MS,
    ): AlphaOverlayBrokerProtocol.BrokerNotificationsFeedOutcome
}

/**
 * Live Binder IPC client for `ai.alphacompute.ipc.ACTION_AGENT_BROKER` (`IAlphaAgentBroker`).
 *
 * Implements wire-exact `IAlphaAgentBroker.request(...)` + `IAlphaRequestCallback` Binder
 * transaction framing for `/api/conversations`, `/api/alpha/control/{state,lease,stop}`,
 * and read-only `/api/notifications`.
 */
class AlphaOverlayAgentClient internal constructor(
    private val appContext: Context?,
    private val binderTransport: BinderTransport,
    private val transientRetryBackoffMs: Long = DEFAULT_TRANSIENT_RETRY_BACKOFF_MS,
    private val recoveryScope: CoroutineScope = CoroutineScope(Dispatchers.Default),
    private val waitForRebind: suspend (Long) -> Unit = { delay(it) },
    private val askBeforeActingProvider: () -> Boolean = {
        appContext?.let { AlphaShareChoices.readAskBeforeActing(it) } ?: false
    },
) : OverlayChatTransport, OverlayHudTransport {
    constructor(context: Context) : this(
        appContext = context.applicationContext,
        binderTransport = AndroidBinderTransport(context.applicationContext),
    )

    internal interface BinderTransport {
        fun bindService(connection: ServiceConnection): Boolean
        fun unbindService(connection: ServiceConnection)
        fun sendRequest(
            broker: IBinder,
            frame: AlphaOverlayBrokerProtocol.BrokerRequestFrame,
            onResponse: (BinderHttpResponse) -> Unit,
        ): Boolean
        fun sendAbort(broker: IBinder, callId: String)
    }

    private val sessions = ResidentSessions()
    val ownerSession = sessions.session
    val firstOwner = sessions.firstOwner
    private class Destination(val session: ResidentSession?, val id: String? = null, val fresh: Boolean = false)
    private val destination = AtomicReference(Destination(null))
    val conversationId: String? get() = destination.get().takeIf { it.session === ownerSession.value }?.id
    private val bindLock = Any()
    private var connection: BrokerConnection? = null
    private var retryJob: Job? = null
    private var retryCount = 0
    @Volatile
    private var wantsBinding = false
    @Volatile
    private var remoteBroker: IBinder? = null
    private val chatTurns = ChatTurnTickets { id, leave -> ChatTurnTickets.retire(remoteBroker, id, leave) }

    internal fun retireChatTurn() = chatTurns.leave()


    private val _connected = MutableStateFlow(false)
    val connected: StateFlow<Boolean> = _connected.asStateFlow()
    private val _canReconnect = MutableStateFlow(false)
    internal val canReconnect = _canReconnect.asStateFlow()

    private inner class BrokerConnection : ServiceConnection {
        var ready = CompletableDeferred<IBinder?>()
        private var callbackDeadline: Job? = null

        fun awaitCallbackLocked() {
            callbackDeadline = recoveryScope.launch {
                waitForRebind(REBIND_WAIT_TIMEOUT_MS)
                synchronized(bindLock) {
                    if (isActive && wantsBinding && connection === this@BrokerConnection && remoteBroker == null) {
                        failedBindingLocked()
                    }
                }
            }
        }

        fun cancelCallbackDeadlineLocked() {
            callbackDeadline?.cancel()
            callbackDeadline = null
        }

        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            synchronized(bindLock) {
                if (connection !== this) return
                cancelCallbackDeadlineLocked()
                if (service == null) {
                    failedBindingLocked()
                    return
                }
                cancelRetriesLocked()
                remoteBroker = service
                if (appContext != null) sessions.bind(service)
                _connected.value = true
                ready.complete(service)
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            synchronized(bindLock) {
                if (connection !== this) return
                cancelCallbackDeadlineLocked()
                if (!wantsBinding) {
                    releaseBindingLocked()
                    return
                }
                clearBrokerLocked()
                if (ready.isCompleted) ready = CompletableDeferred()
                scheduleRebindLocked()
            }
        }

        override fun onBindingDied(name: ComponentName?) {
            synchronized(bindLock) {
                if (connection === this) rebindLocked()
            }
        }

        override fun onNullBinding(name: ComponentName?) {
            synchronized(bindLock) {
                if (connection === this) failedBindingLocked()
            }
        }
    }

    private fun clearBrokerLocked() {
        retireChatTurn()
        remoteBroker = null
        sessions.bind(null)
        destination.set(Destination(null))
        _connected.value = false
    }

    private fun releaseBindingLocked() {
        val retired = connection
        connection = null
        clearBrokerLocked()
        if (retired == null) return
        retired.cancelCallbackDeadlineLocked()
        retired.ready.complete(null)
        try {
            binderTransport.unbindService(retired)
        } catch (_: RuntimeException) {
        }
    }

    private fun rebindLocked() {
        val wasConnected = remoteBroker != null
        releaseBindingLocked()
        if (wasConnected && wantsBinding) bindLocked() else scheduleRebindLocked()
    }

    private fun failedBindingLocked() {
        releaseBindingLocked()
        scheduleRebindLocked()
    }

    private fun cancelRetriesLocked() {
        retryJob?.cancel()
        retryJob = null
        retryCount = 0
        _canReconnect.value = false
    }

    private fun scheduleRebindLocked() {
        if (!wantsBinding || retryJob != null) return
        if (retryCount >= REBIND_DELAYS_MS.size) {
            _canReconnect.value = true
            return
        }
        val backoff = REBIND_DELAYS_MS[retryCount++]
        retryJob = recoveryScope.launch {
            waitForRebind(backoff)
            synchronized(bindLock) {
                if (!isActive || !wantsBinding || remoteBroker != null) return@synchronized
                retryJob = null
                releaseBindingLocked()
                bindLocked()
            }
        }
    }

    private fun recoverDeadBinding(deadBroker: IBinder) {
        synchronized(bindLock) {
            if (remoteBroker === deadBroker) rebindLocked()
        }
    }

    private suspend fun ensureConnected(waitTimeoutMs: Long = REBIND_WAIT_TIMEOUT_MS): IBinder? {
        val pending = synchronized(bindLock) {
            val current = remoteBroker
            if (current != null) {
                if (current.isBinderAlive) return current
                releaseBindingLocked()
            }
            if (!wantsBinding) return null
            if (connection == null && (_canReconnect.value || retryJob != null || !bindLocked())) return null
            connection?.ready ?: return null
        }
        val broker = withTimeoutOrNull(waitTimeoutMs) { pending.await() } ?: return null
        return synchronized(bindLock) {
            broker.takeIf { connection?.ready === pending && remoteBroker === it && it.isBinderAlive }
        }
    }

    private fun bindLocked(): Boolean {
        _canReconnect.value = false
        val attempt = BrokerConnection()
        connection = attempt
        val accepted = try {
            binderTransport.bindService(attempt)
        } catch (_: RuntimeException) {
            false
        }
        if (connection === attempt) {
            if (!accepted) failedBindingLocked()
            else if (wantsBinding && remoteBroker == null && retryJob == null) attempt.awaitCallbackLocked()
        }
        return accepted && connection != null
    }

    /** Attempts to bind to the resident `IAlphaAgentBroker` service; silent no-op if unavailable. */
    fun bind(): Boolean {
        synchronized(bindLock) {
            wantsBinding = true
            if (remoteBroker?.isBinderAlive == false) releaseBindingLocked()
            if (connection != null || retryJob != null || _canReconnect.value) return _connected.value
            return bindLocked()
        }
    }

    // spec/app/assistant/composer.md, "Another owner or agent session drops the editor, the attachments and any send in hand"
    internal fun reconnect() {
        synchronized(bindLock) {
            if (!wantsBinding || !_canReconnect.value || remoteBroker != null || retryJob != null) return
            releaseBindingLocked()
            bindLocked()
        }
    }

    internal fun pauseRecovery() {
        synchronized(bindLock) {
            wantsBinding = false
            cancelRetriesLocked()
            if (remoteBroker?.isBinderAlive != true) releaseBindingLocked()
        }
    }

    /** Unbinds cleanly when the overlay Activity stops. */
    fun unbind() {
        synchronized(bindLock) {
            wantsBinding = false
            cancelRetriesLocked()
            releaseBindingLocked()
        }
    }

    fun restoreConversation(session: ResidentSession?, savedId: String?, startFresh: Boolean) {
        if (session !== ownerSession.value) return
        retireChatTurn()
        destination.set(Destination(session, savedId?.takeUnless { startFresh }, startFresh))
    }

    /** Drops the cached conversation so the next turn is sent to a newly created conversation. */
    fun resetConversation() {
        retireChatTurn()
        destination.set(Destination(ownerSession.value, fresh = true))
    }

    /** Polls `GET /api/alpha/control/state` over Binder; returns null when broker is absent. */
    override suspend fun fetchControlState(
        timeoutMs: Long,
    ): AlphaOverlayBrokerProtocol.BrokerControlSnapshot? {
        val frame = AlphaOverlayBrokerProtocol.buildControlStateRequest(nextCallId("state"))
        val response = executeRequest(frame, timeoutMs) ?: return null
        if (response.errorCode != null || response.status !in 200..299 || response.bodyUtf8.isBlank()) return null
        return AlphaOverlayBrokerProtocol.parseControlStateResponse(response.bodyUtf8)
    }

    /**
     * Dispatches instant kill-switch stop over Binder (`POST /api/alpha/control/stop`).
     * Returns an honest outcome with the updated control snapshot when accepted.
     */
    override suspend fun sendControlStop(
        reason: String,
        timeoutMs: Long,
    ): AlphaOverlayBrokerProtocol.BrokerControlActionOutcome {
        val session = ownerSession.value
        val current = remoteBroker
        if (current == null) {
            if (ensureConnected(minOf(timeoutMs, REBIND_WAIT_TIMEOUT_MS)) == null) {
                return AlphaOverlayBrokerProtocol.BrokerControlActionOutcome.Unavailable(
                    "Alpha Core is not connected.",
                )
            }
        } else if (!current.isBinderAlive) {
            recoverDeadBinding(current)
            return AlphaOverlayBrokerProtocol.BrokerControlActionOutcome.Unavailable(
                "Alpha Core connection reset. Try Stop again.",
            )
        }
        val stopFrame = AlphaOverlayBrokerProtocol.buildControlStopRequest(nextCallId("stop"), reason)
        val response = executeRequest(stopFrame, timeoutMs, allowDeadRebindRetry = false, session = session)
            ?: return AlphaOverlayBrokerProtocol.BrokerControlActionOutcome.Unavailable(
                "Alpha Core did not acknowledge Stop before timing out.",
            )
        if (response.errorCode != null) {
            val detail = AlphaOverlayBrokerProtocol.formatBrokerErrorMessage(
                errorCode = response.errorCode,
                errorMessage = response.errorMessage,
                fallback = "Alpha Core could not stop the session right now.",
            )
            return AlphaOverlayBrokerProtocol.BrokerControlActionOutcome.Rejected(response.status, detail)
        }
        if (response.status !in 200..299) {
            return AlphaOverlayBrokerProtocol.BrokerControlActionOutcome.Rejected(
                response.status,
                "Alpha Core returned HTTP ${response.status} for Stop.",
            )
        }
        val snapshot = response.bodyUtf8
            .takeIf { it.isNotBlank() }
            ?.let { AlphaOverlayBrokerProtocol.parseControlStateResponse(it) }
        return AlphaOverlayBrokerProtocol.BrokerControlActionOutcome.Accepted(snapshot)
    }

    override suspend fun sendControlResume(
        takeoverId: String,
        timeoutMs: Long,
    ): AlphaOverlayBrokerProtocol.BrokerControlActionOutcome {
        val session = ownerSession.value
        val current = remoteBroker
        if (current == null) {
            if (ensureConnected(minOf(timeoutMs, REBIND_WAIT_TIMEOUT_MS)) == null) {
                return AlphaOverlayBrokerProtocol.BrokerControlActionOutcome.Unavailable(
                    "Alpha Core is not connected. Cannot resume session.",
                )
            }
        } else if (!current.isBinderAlive) {
            recoverDeadBinding(current)
            return AlphaOverlayBrokerProtocol.BrokerControlActionOutcome.Unavailable(
                "Alpha Core connection reset. Try Resume again.",
            )
        }
        val frame = AlphaOverlayBrokerProtocol.buildControlResumeRequest(nextCallId("resume"), takeoverId)
        val response = executeRequest(frame, timeoutMs, allowDeadRebindRetry = false, session = session)
            ?: return AlphaOverlayBrokerProtocol.BrokerControlActionOutcome.Unavailable(
                "Alpha Core did not respond to Resume before timing out.",
            )
        if (response.errorCode != null) {
            val detail = AlphaOverlayBrokerProtocol.formatBrokerErrorMessage(
                errorCode = response.errorCode,
                errorMessage = response.errorMessage,
                fallback = "Alpha Core could not resume the session right now.",
            )
            return AlphaOverlayBrokerProtocol.BrokerControlActionOutcome.Rejected(response.status, detail)
        }
        if (response.status !in 200..299) {
            return AlphaOverlayBrokerProtocol.BrokerControlActionOutcome.Rejected(
                response.status,
                "Alpha Core could not resume yet (HTTP ${response.status}).",
            )
        }
        val snapshot = response.bodyUtf8
            .takeIf { it.isNotBlank() }
            ?.let { AlphaOverlayBrokerProtocol.parseControlStateResponse(it) }
        return AlphaOverlayBrokerProtocol.BrokerControlActionOutcome.Accepted(snapshot)
    }

    /** Dispatches a live Ask Alpha turn over `IAlphaAgentBroker`, matching Photos-to-Chat `/api/conversations/{id}/messages`. */
    override suspend fun sendChat(
        prompt: String,
        activeContext: ActiveAppContext?,
        sharedAttachments: List<String>,
        nextSnapId: Int,
        timeoutMs: Long,
    ): AlphaOverlayBrokerProtocol.BrokerChatOutcome = sendChat(
        prompt = prompt,
        activeContext = activeContext,
        sharedAttachments = sharedAttachments,
        images = emptyList(),
        nextSnapId = nextSnapId,
        timeoutMs = timeoutMs,
    )

    override suspend fun sendChat(
        prompt: String,
        activeContext: ActiveAppContext?,
        sharedAttachments: List<String>,
        images: List<AlphaOverlayBrokerProtocol.OverlayImageAttachment>,
        nextSnapId: Int,
        timeoutMs: Long,
    ): AlphaOverlayBrokerProtocol.BrokerChatOutcome = sendChatFor(
        ownerSession.value, prompt, activeContext, sharedAttachments, images, nextSnapId, timeoutMs,
    )

    internal suspend fun sendReviewedEmail(
        session: ResidentSession?,
        turn: ReviewedEmailTurn,
        nextSnapId: Int,
        current: () -> Boolean,
    ): AlphaOverlayBrokerProtocol.BrokerChatOutcome {
        val unavailable = AlphaOverlayBrokerProtocol.BrokerChatOutcome.Unavailable("Couldn’t confirm delivery. Check this chat.")
        if (!current() || session !== ownerSession.value) return unavailable
        val call = chatTurns.start()
        val target = resolveDestination(session, destination.get(), DEFAULT_TIMEOUT_MS) ?: return unavailable
        val conversation = target.id ?: return unavailable
        if (!current() || session !== ownerSession.value || destination.get() !== target) return unavailable
        val frame = AlphaOverlayBrokerProtocol.buildConversationMessageRequest(
            callId = call(),
            conversationId = conversation,
            prompt = turn.question,
            reviewedEmail = turn.email,
        )
        val response = executeRequest(
            frame, AlphaOverlayBrokerProtocol.CHAT_TIMEOUT_MS, allowDeadRebindRetry = false, session = session,
            canDispatch = { current() && destination.get() === target },
        ) ?: return unconfirmed()
        return toBrokerChatOutcome(response, nextSnapId)
    }

    internal suspend fun sendChatFor(
        session: ResidentSession?,
        prompt: String,
        activeContext: ActiveAppContext?,
        sharedAttachments: List<String>,
        images: List<AlphaOverlayBrokerProtocol.OverlayImageAttachment>,
        nextSnapId: Int,
        timeoutMs: Long = AlphaOverlayBrokerProtocol.CHAT_TIMEOUT_MS,
        calendarDelivery: Boolean = false,
        calendarOwner: Boolean = false,
        origin: SubmissionOrigin = SubmissionOrigin.Owner,
        contextCurrent: () -> Boolean = { appContext == null },
    ): AlphaOverlayBrokerProtocol.BrokerChatOutcome {
        val call = chatTurns.start()
        val selected = destination.get()
        val broker = ensureConnected(minOf(timeoutMs, REBIND_WAIT_TIMEOUT_MS))
            ?: return AlphaOverlayBrokerProtocol.BrokerChatOutcome.Unavailable(
                "Alpha Core is not connected. Open Alpha Phone to chat.",
            )
        if (session !== ownerSession.value || (session == null && appContext != null)) {
            return AlphaOverlayBrokerProtocol.BrokerChatOutcome.Unavailable("Alpha is still connecting to your account.")
        }
        val choice = origin == SubmissionOrigin.Choice
        val screen = activeContext.takeUnless { choice }
        val askBeforeActing = askBeforeActingProvider()
        val target = resolveDestination(session, selected, minOf(timeoutMs, DEFAULT_TIMEOUT_MS))
        val id = target?.id
            ?: return AlphaOverlayBrokerProtocol.BrokerChatOutcome.Unavailable("Could not open this chat. Check the conversation.")
        fun current() = broker === remoteBroker && session === ownerSession.value && target === destination.get()
        val canDispatch = {
            current() && (screen == null || !screen.isSensitive &&
                (appContext == null || SeeScreenPreferenceSync.readSeeScreenEnabled(appContext)) && contextCurrent())
        }
        val sent = AlphaOverlayBrokerProtocol.ChatPost(session.takeIf { calendarDelivery && !choice }, id, UUID.randomUUID().toString())
        suspend fun post(): BinderHttpResponse? {
            val frame = AlphaOverlayBrokerProtocol.buildConversationMessageRequest(
                call(), id, prompt, screen, images, sharedAttachments, askBeforeActing,
                clientMessageId = sent.requestId, calendarDelivery = sent.session != null, calendarOwner = calendarOwner,
                replyChoice = choice,
            )
            return executeRequest(frame, timeoutMs, allowDeadRebindRetry = false, session = session, canDispatch = canDispatch)
        }

        // spec/app/assistant/index.md, "Every message asked is posted exactly once, under a new ticket, whoever gave the text, with the screen showing and never a sensitive one"
        var response = post() ?: return unconfirmed()
        if (response.refusedBeforeDispatch() && current()) {
            delay(transientRetryBackoffMs)
            if (!current()) return unconfirmed()
            response = post() ?: return unconfirmed()
        }
        return if (current()) toBrokerChatOutcome(response, nextSnapId, sent) else unconfirmed()
    }

    internal suspend fun pullCalendar(
        origin: CalendarOrigin,
        current: () -> Boolean,
        persist: suspend (CalendarCompletion) -> Boolean,
    ): Boolean {
        val target = destination.get()
        val session = target.session ?: return false
        val service = remoteBroker ?: return false
        if (!origin.matches(session) || origin.conversationId != target.id) return false
        val broker = IAlphaAgentBroker.Stub.asInterface(service) ?: return false
        return pullCalendarCompletion(broker, origin, {
            remoteBroker === service && destination.get() === target && ownerSession.value === session && current()
        }, persist)
    }

    private fun BinderHttpResponse.refusedBeforeDispatch(): Boolean =
        status == 500 && bodyUtf8.isEmpty() && errorCode == AlphaIpcContract.FAIL_NOT_READY && errorMessage == "NOT_READY"

    private suspend fun resolveDestination(
        session: ResidentSession?,
        selected: Destination,
        timeoutMs: Long,
    ): Destination? {
        fun current() = selected === destination.get() && session === ownerSession.value
        if (!current() || (selected.session != null && selected.session !== session)) return null
        if (selected.id != null) return selected.takeIf { AlphaIpcContract.isConversationId(selected.id) }

        fun pin(id: String): Destination? {
            val resolved = Destination(session, id)
            return resolved.takeIf { current() && destination.compareAndSet(selected, resolved) }
        }
        if (!selected.fresh) {
            val list = executeRequest(
                AlphaOverlayBrokerProtocol.buildConversationListRequest(nextCallId("conv-list")),
                timeoutMs, allowDeadRebindRetry = false, session = session, canDispatch = ::current,
            ) ?: return null
            if (!current() || list.errorCode != null || list.status !in 200..299) return null
            val entries = runCatching { org.json.JSONObject(list.bodyUtf8).getJSONArray("conversations") }.getOrNull()
                ?: return null
            if (entries.length() > 0) {
                val id = AlphaOverlayBrokerProtocol.conversationId(entries.optJSONObject(0)) ?: return null
                return pin(id)
            }
        }
        val created = executeRequest(
            AlphaOverlayBrokerProtocol.buildConversationCreateRequest(nextCallId("conv-new")),
            timeoutMs, allowDeadRebindRetry = false, session = session, canDispatch = ::current,
        ) ?: return null
        if (created.errorCode != null || created.status !in 200..299) return null
        val id = AlphaOverlayBrokerProtocol.parseConversationId(created.bodyUtf8, creating = true) ?: return null
        return pin(id)
    }

    private fun unconfirmed(status: Int = 0) = AlphaOverlayBrokerProtocol.BrokerChatOutcome.Failed(
        status, AlphaOverlayBrokerProtocol.UNCONFIRMED_CHAT_MESSAGE, canRetry = false,
    )

    private fun toBrokerChatOutcome(
        response: BinderHttpResponse,
        nextSnapId: Int,
        sent: AlphaOverlayBrokerProtocol.ChatPost? = null,
    ): AlphaOverlayBrokerProtocol.BrokerChatOutcome {
        if (response.errorCode != null) {
            val refused = response.refusedBeforeDispatch()
            if (!refused && response.errorCode != "CONTEXT_EXPIRED") return unconfirmed(response.status)
            val detail = AlphaOverlayBrokerProtocol.formatBrokerErrorMessage(
                response.errorCode, response.errorMessage, AlphaOverlayBrokerProtocol.UNCONFIRMED_CHAT_MESSAGE,
            )
            return AlphaOverlayBrokerProtocol.BrokerChatOutcome.Failed(response.status, detail, canRetry = refused)
        }
        return AlphaOverlayBrokerProtocol.decodeChatOutcome(response.bodyUtf8, response.status, nextSnapId, sent)
            ?: unconfirmed(response.status)
    }

    /**
     * Fetches the live read-only notification feed (`GET /api/notifications?nativeTransport=true`)
     * over Binder and filters every entry fail-closed through `NotificationPrivacyFilter`.
     */
    override suspend fun fetchNotificationsFeed(
        limit: Int,
        timeoutMs: Long,
    ): AlphaOverlayBrokerProtocol.BrokerNotificationsFeedOutcome {
        val session = ownerSession.value
        if (ensureConnected(minOf(timeoutMs, REBIND_WAIT_TIMEOUT_MS)) == null) {
            return AlphaOverlayBrokerProtocol.BrokerNotificationsFeedOutcome.Unavailable(
                "Alpha Core is not connected.",
            )
        }
        return withTimeoutOrNull(timeoutMs) {
            withContext(Dispatchers.Default) { readDigest(session, limit, timeoutMs) }
        } ?: AlphaOverlayBrokerProtocol.BrokerNotificationsFeedOutcome.Unavailable("Notification feed timed out.")
    }

    private suspend fun readDigest(
        session: ResidentSession?,
        limit: Int,
        timeoutMs: Long,
    ): AlphaOverlayBrokerProtocol.BrokerNotificationsFeedOutcome {
        val window = NotificationWindow()
        while (window.needsPage) {
            val response = executeRequest(window.request(nextCallId("notif"), limit), timeoutMs, session = session)
                ?: return AlphaOverlayBrokerProtocol.BrokerNotificationsFeedOutcome.Unavailable("Notification feed unavailable.")
            if (response.errorCode != null || response.status !in 200..299) {
                val message = when (response.status) {
                    503 -> "Notification inbox is starting up."
                    409 -> "Notification inbox changed. Refreshing."
                    else -> "Could not load notifications from Alpha Core."
                }
                return AlphaOverlayBrokerProtocol.BrokerNotificationsFeedOutcome.Failed(response.status, message)
            }
            if (!window.append(response.bodyUtf8)) {
                return AlphaOverlayBrokerProtocol.BrokerNotificationsFeedOutcome.Failed(
                    response.status, "Notification feed returned an unexpected page.",
                )
            }
        }
        val unavailable = AlphaOverlayBrokerProtocol.BrokerNotificationsFeedOutcome.Unavailable(
            "Notification privacy settings unavailable.",
        )
        val context = appContext ?: return unavailable
        fun current() = session != null && session === ownerSession.value && AlphaIpcContract.isInteractiveAndUnlocked(context)
        if (!current()) return unavailable
        val entries = window.digest(locked = false, unlocked = true) { packages ->
            NotificationDigestPolicy.read(context, packages)
        } ?: return unavailable
        if (!current()) return unavailable
        return AlphaOverlayBrokerProtocol.BrokerNotificationsFeedOutcome.Loaded(entries, window.partial)
    }

    /** Resolves a human-readable app label from Android's real `PackageManager`. */
    fun resolveInstalledAppLabel(packageName: String): String? {
        val ctx = appContext ?: return null
        if (packageName.isBlank()) return null
        return runCatching {
            val pm = ctx.packageManager
            val info = pm.getApplicationInfo(packageName, 0)
            pm.getApplicationLabel(info)?.toString()?.takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    private suspend fun executeRequest(
        frame: AlphaOverlayBrokerProtocol.BrokerRequestFrame,
        timeoutMs: Long,
        allowDeadRebindRetry: Boolean = true,
        session: ResidentSession? = ownerSession.value,
        canDispatch: () -> Boolean = { true },
    ): BinderHttpResponse? = withContext(Dispatchers.IO) {
        val broker = ensureConnected(minOf(timeoutMs, REBIND_WAIT_TIMEOUT_MS)) ?: return@withContext null
        if (session !== ownerSession.value || (session == null && appContext != null)) return@withContext null
        val scoped = if (session == null) frame else frame.copy(
            headersJson = org.json.JSONObject(frame.headersJson)
                .put("X-Alpha-Owner-Scope", session.ownerScope)
                .put("X-Alpha-Owner-Epoch", session.epoch.toString())
                .toString(),
        )
        val payload = frame.inlineBody
        if (payload != null && payload.size > AlphaOverlayBrokerProtocol.MAX_PFD_BODY_BYTES) {
            return@withContext BinderHttpResponse(
                status = 413,
                bodyUtf8 = "",
                errorCode = "TOO_LARGE",
                errorMessage = "Request payload exceeded Binder transfer limit.",
            )
        }
        val deferred = CompletableDeferred<BinderHttpResponse?>()
        try {
            if (!canDispatch() || (appContext != null && !allowsDispatch(frame.path, AlphaIpcContract.isInteractiveAndUnlocked(appContext)))) {
                return@withContext BinderHttpResponse(412, "", "CONTEXT_EXPIRED", "Context changed. Review your message before trying again.")
            }
            if (session !== ownerSession.value) return@withContext null
            val transacted = binderTransport.sendRequest(broker, scoped) { response ->
                deferred.complete(response)
            }
            if (!transacted) {
                return@withContext null
            }
        } catch (_: DeadObjectException) {
            recoverDeadBinding(broker)
            if (session == null && allowDeadRebindRetry && wantsBinding) {
                return@withContext executeRequest(frame, timeoutMs, allowDeadRebindRetry = false, session = session, canDispatch = canDispatch)
            }
            return@withContext null
        } catch (_: RemoteException) {
            return@withContext null
        } catch (_: SecurityException) {
            return@withContext null
        } catch (_: java.io.IOException) {
            return@withContext null
        } catch (_: RuntimeException) {
            return@withContext null
        }

        val response = try {
            withTimeoutOrNull(timeoutMs) { deferred.await() }
        } catch (cancelled: CancellationException) {
            if (!deferred.isCompleted) {
                abortQuietly(broker, frame.callId)
            }
            throw cancelled
        }
        if (response == null && !deferred.isCompleted) {
            abortQuietly(broker, frame.callId)
        }
        response.takeIf { session == null || session === ownerSession.value }
    }

    private fun abortQuietly(broker: IBinder, callId: String) {
        if (callId.isBlank() || !broker.isBinderAlive) return
        try {
            binderTransport.sendAbort(broker, callId)
        } catch (_: DeadObjectException) {
            recoverDeadBinding(broker)
        } catch (_: RemoteException) {
        } catch (_: SecurityException) {
        } catch (_: RuntimeException) {
        }
    }

    private fun nextCallId(prefix: String): String =
        "overlay-$prefix-${UUID.randomUUID().toString().take(8)}"

    internal data class BinderHttpResponse(
        val status: Int,
        val bodyUtf8: String,
        val errorCode: String? = null,
        val errorMessage: String? = null,
    )

    internal sealed interface ResponsePayload {
        data class Data(val bytes: ByteArray) : ResponsePayload
        data object TooLarge : ResponsePayload
    }

    private class AndroidBinderTransport(
        private val appContext: Context,
    ) : BinderTransport {
        override fun bindService(connection: ServiceConnection): Boolean {
            if (!AlphaCrossAppIntents.hasTrustedCore(appContext)) return false
            val intent = Intent(AlphaOverlayBrokerProtocol.ACTION_AGENT_BROKER).apply {
                setPackage(AlphaOverlayBrokerProtocol.CORE_PACKAGE)
            }
            return appContext.bindService(intent, connection, AlphaBinderContract.agentBrokerBindFlags())
        }

        override fun unbindService(connection: ServiceConnection) {
            appContext.unbindService(connection)
        }

        override fun sendRequest(
            broker: IBinder,
            frame: AlphaOverlayBrokerProtocol.BrokerRequestFrame,
            onResponse: (BinderHttpResponse) -> Unit,
        ): Boolean {
            val callback = object : Binder() {
                override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                    return when (code) {
                        INTERFACE_TRANSACTION -> {
                            reply?.writeString(AlphaOverlayBrokerProtocol.REQUEST_CALLBACK_DESCRIPTOR)
                            true
                        }
                        AlphaOverlayBrokerProtocol.CALLBACK_ON_RESPONSE -> {
                            data.enforceInterface(AlphaOverlayBrokerProtocol.REQUEST_CALLBACK_DESCRIPTOR)
                            val callId = data.readString()
                            val status = data.readInt()
                            val inlineBytes = data.createByteArray()
                            val pfd = if (data.readInt() != 0) {
                                ParcelFileDescriptor.CREATOR.createFromParcel(data)
                            } else {
                                null
                            }
                            if (callId == frame.callId) {
                                onResponse(buildCallbackResponse(status, readResponsePayload(inlineBytes, pfd)))
                            } else {
                                runCatching { pfd?.close() }
                            }
                            true
                        }
                        AlphaOverlayBrokerProtocol.CALLBACK_ON_ERROR -> {
                            data.enforceInterface(AlphaOverlayBrokerProtocol.REQUEST_CALLBACK_DESCRIPTOR)
                            if (data.readString() != frame.callId) return true
                            val failCode = data.readString().orEmpty()
                            val message = data.readString().orEmpty()
                            onResponse(
                                BinderHttpResponse(
                                    status = 500,
                                    bodyUtf8 = "",
                                    errorCode = failCode.ifBlank { "BROKER_ERROR" },
                                    errorMessage = message,
                                ),
                            )
                            true
                        }
                        else -> super.onTransact(code, data, reply, flags)
                    }
                }
            }

            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            var bodyPipeReadEnd: ParcelFileDescriptor? = null
            try {
                val payload = frame.inlineBody
                data.writeInterfaceToken(AlphaOverlayBrokerProtocol.BROKER_DESCRIPTOR)
                data.writeString(frame.callId)
                data.writeString(frame.method)
                data.writeString(frame.path)
                if (payload != null && payload.size > AlphaOverlayBrokerProtocol.INLINE_BODY_LIMIT_BYTES) {
                    val pipe = ParcelFileDescriptor.createPipe()
                    bodyPipeReadEnd = pipe[0]
                    val writeEnd = pipe[1]
                    try {
                        Thread(
                            {
                                runCatching {
                                    ParcelFileDescriptor.AutoCloseOutputStream(writeEnd).use { out ->
                                        out.write(payload)
                                        out.flush()
                                    }
                                }
                            },
                            "AlphaOverlayBinderPfdWriter",
                        ).apply { isDaemon = true }.start()
                    } catch (t: Throwable) {
                        runCatching { writeEnd.close() }
                        throw t
                    }
                    data.writeByteArray(null)
                    data.writeInt(1)
                    bodyPipeReadEnd.writeToParcel(data, 0)
                } else {
                    data.writeByteArray(payload)
                    data.writeInt(0)
                }
                data.writeString(frame.headersJson)
                data.writeStrongBinder(callback)

                val transacted = broker.transact(
                    AlphaOverlayBrokerProtocol.TRANSACTION_REQUEST,
                    data,
                    reply,
                    0,
                )
                if (!transacted) return false
                reply.readException()
                return true
            } finally {
                runCatching { bodyPipeReadEnd?.close() }
                data.recycle()
                reply.recycle()
            }
        }

        override fun sendAbort(broker: IBinder, callId: String) {
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            try {
                data.writeInterfaceToken(AlphaOverlayBrokerProtocol.BROKER_DESCRIPTOR)
                data.writeString(callId)
                broker.transact(AlphaOverlayBrokerProtocol.TRANSACTION_ABORT, data, reply, 0)
                reply.readException()
            } finally {
                data.recycle()
                reply.recycle()
            }
        }
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS: Long = AlphaOverlayBrokerProtocol.DEFAULT_TIMEOUT_MS
        const val CHAT_TIMEOUT_MS: Long = AlphaOverlayBrokerProtocol.CHAT_TIMEOUT_MS
        internal const val DEFAULT_TRANSIENT_RETRY_BACKOFF_MS: Long = 1_500L
        internal const val REBIND_WAIT_TIMEOUT_MS: Long = 3_000L
        private val REBIND_DELAYS_MS = longArrayOf(500L, 1_500L, 4_500L)
        internal const val MAX_READ_BYTES: Int = 512 * 1024

        internal fun readResponsePayload(
            inlineBytes: ByteArray?,
            pfd: ParcelFileDescriptor?,
        ): ResponsePayload {
            if (pfd != null) {
                return try {
                    ParcelFileDescriptor.AutoCloseInputStream(pfd).use { input ->
                        readBoundedStream(input, MAX_READ_BYTES)
                    }
                } catch (_: Exception) {
                    ResponsePayload.Data(inlineBytes ?: ByteArray(0))
                }
            }
            return ResponsePayload.Data(inlineBytes ?: ByteArray(0))
        }

        internal fun readBoundedStream(
            input: InputStream,
            maxBytes: Int = MAX_READ_BYTES,
        ): ResponsePayload {
            val out = ByteArrayOutputStream()
            val buf = ByteArray(4096)
            var total = 0
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                total += read
                if (total > maxBytes) return ResponsePayload.TooLarge
                out.write(buf, 0, read)
            }
            return ResponsePayload.Data(out.toByteArray())
        }

        internal fun buildCallbackResponse(
            status: Int,
            payload: ResponsePayload,
        ): BinderHttpResponse = when (payload) {
            is ResponsePayload.TooLarge -> BinderHttpResponse(
                status = 413,
                bodyUtf8 = "",
                errorCode = "TOO_LARGE",
                errorMessage = "Response payload exceeded Binder transfer limit.",
            )
            is ResponsePayload.Data -> BinderHttpResponse(
                status = status,
                bodyUtf8 = payload.bytes.toString(StandardCharsets.UTF_8),
            )
        }

        internal fun allowsDispatch(path: String, interactive: Boolean): Boolean =
            interactive || path == AlphaOverlayBrokerProtocol.PATH_CONTROL_STOP
    }
}
