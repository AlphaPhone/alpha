package ai.alphacompute.os.overlay.ipc

import ai.alphacompute.nativeapp.common.ipc.AlphaShareChoices
import ai.alphacompute.nativeapp.common.ipc.ReviewedEmailTurn
import ai.alphacompute.os.overlay.model.ActiveAppContext
import android.app.KeyguardManager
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
import android.os.UserManager
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Transport seam for live Ask Alpha chat requests (unified conversations + legacy chat) to Alpha Core. */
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
 * transaction framing for `/api/chat`, `/api/alpha/control/{state,lease,stop}`,
 * and read-only `/api/notifications`.
 */
class AlphaOverlayAgentClient internal constructor(
    private val appContext: Context?,
    private val binderTransport: BinderTransport,
    private val transientRetryBackoffMs: Long = DEFAULT_TRANSIENT_RETRY_BACKOFF_MS,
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
    val conversationId: String? get() = cachedConversation?.takeIf { it.first === ownerSession.value }?.second
    private val bindLock = Any()
    private val bound = AtomicBoolean(false)
    private val wantsBinding = AtomicBoolean(false)
    @Volatile
    private var remoteBroker: IBinder? = null
    @Volatile
    private var cachedConversation: Pair<ResidentSession?, String>? = null
    private var startFreshConversation: Boolean = false
    private var connectSignal: CompletableDeferred<IBinder?> = CompletableDeferred()

    private val _connected = MutableStateFlow(false)
    val connected: StateFlow<Boolean> = _connected.asStateFlow()

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            synchronized(bindLock) {
                if (bound.get() && service != null) {
                    remoteBroker = service
                    if (appContext != null) sessions.bind(service)
                    _connected.value = true
                    if (!connectSignal.isCompleted) {
                        connectSignal.complete(service)
                    }
                } else {
                    remoteBroker = null
                    _connected.value = false
                }
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            synchronized(bindLock) {
                remoteBroker = null
                sessions.bind(null)
                cachedConversation = null
                _connected.value = false
                if (connectSignal.isCompleted) {
                    connectSignal = CompletableDeferred()
                }
            }
        }

        override fun onBindingDied(name: ComponentName?) {
            val shouldRebind: Boolean
            synchronized(bindLock) {
                releaseDeadBindingLocked()
                shouldRebind = wantsBinding.get()
            }
            if (shouldRebind) {
                bind()
            }
        }

        override fun onNullBinding(name: ComponentName?) {
            synchronized(bindLock) {
                releaseDeadBindingLocked()
                if (!connectSignal.isCompleted) {
                    connectSignal.complete(null)
                }
            }
        }
    }

    private fun releaseDeadBinding() {
        synchronized(bindLock) {
            releaseDeadBindingLocked()
        }
    }

    private fun releaseDeadBindingLocked() {
        sessions.bind(null)
        if (bound.compareAndSet(true, false)) {
            try {
                binderTransport.unbindService(connection)
            } catch (_: IllegalArgumentException) {
            } catch (_: RuntimeException) {
            }
        }
        remoteBroker = null
        cachedConversation = null
        _connected.value = false
        if (connectSignal.isCompleted) {
            connectSignal = CompletableDeferred()
        }
    }

    private fun recoverDeadBinding(deadBroker: IBinder) {
        val shouldRebind: Boolean
        synchronized(bindLock) {
            if (remoteBroker !== deadBroker) return
            releaseDeadBindingLocked()
            shouldRebind = wantsBinding.get()
        }
        if (shouldRebind) {
            bind()
        }
    }

    private suspend fun ensureConnected(waitTimeoutMs: Long = REBIND_WAIT_TIMEOUT_MS): IBinder? {
        val existing = remoteBroker
        if (existing != null && existing.isBinderAlive) {
            return existing
        }
        val signal: CompletableDeferred<IBinder?>?
        synchronized(bindLock) {
            val current = remoteBroker
            if (current != null && current.isBinderAlive) {
                return current
            }
            if (current != null && !current.isBinderAlive) {
                releaseDeadBindingLocked()
            }
            if (!wantsBinding.get()) {
                signal = null
            } else {
                if (!bound.get()) {
                    if (!bindLocked()) {
                        signal = null
                    } else {
                        signal = connectSignal
                    }
                } else {
                    signal = connectSignal
                }
            }
        }
        val pending = signal ?: return null
        val reconnected = withTimeoutOrNull(waitTimeoutMs) { pending.await() }
        return reconnected?.takeIf { it.isBinderAlive }
    }

    private fun bindLocked(): Boolean {
        if (connectSignal.isCompleted) {
            connectSignal = CompletableDeferred()
        }
        if (!bound.compareAndSet(false, true)) {
            return _connected.value || bound.get()
        }
        return try {
            val ok = binderTransport.bindService(connection)
            if (!ok) {
                bound.set(false)
                remoteBroker = null
                _connected.value = false
                if (!connectSignal.isCompleted) {
                    connectSignal.complete(null)
                }
            }
            ok
        } catch (_: SecurityException) {
            bound.set(false)
            remoteBroker = null
            _connected.value = false
            if (!connectSignal.isCompleted) {
                connectSignal.complete(null)
            }
            false
        } catch (_: RuntimeException) {
            bound.set(false)
            remoteBroker = null
            _connected.value = false
            if (!connectSignal.isCompleted) {
                connectSignal.complete(null)
            }
            false
        }
    }

    /** Attempts to bind to the resident `IAlphaAgentBroker` service; silent no-op if unavailable. */
    fun bind(): Boolean {
        synchronized(bindLock) {
            wantsBinding.set(true)
            val existing = remoteBroker
            if (bound.get() && existing != null && !existing.isBinderAlive) {
                releaseDeadBindingLocked()
            }
            if (bound.get()) {
                return _connected.value
            }
            return bindLocked()
        }
    }

    /** Unbinds cleanly when the overlay Activity stops. */
    fun unbind() {
        wantsBinding.set(false)
        releaseDeadBinding()
    }

    fun restoreConversation(session: ResidentSession?, savedId: String?, startFresh: Boolean) {
        if (session !== ownerSession.value) return
        cachedConversation = savedId?.takeIf { it.isNotBlank() && !startFresh }?.let { session to it }
        startFreshConversation = startFresh
    }

    /** Drops the cached conversation so the next turn is sent to a newly created conversation. */
    fun resetConversation() {
        cachedConversation = null
        startFreshConversation = true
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

    /** Dispatches a live Ask Alpha turn over `IAlphaAgentBroker`, unified with Photos-to-Chat `/api/conversations/{id}/messages`. */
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
        val conversation = resolveConversationId(session, DEFAULT_TIMEOUT_MS) ?: return unavailable
        if (!current() || session !== ownerSession.value || conversation != conversationId) return unavailable
        val frame = AlphaOverlayBrokerProtocol.buildConversationMessageRequest(
            callId = nextCallId("msg"),
            conversationId = conversation,
            prompt = turn.question,
            reviewedEmail = turn.email,
        )
        val response = executeRequest(
            frame, AlphaOverlayBrokerProtocol.CHAT_TIMEOUT_MS, allowDeadRebindRetry = false, session = session,
        ) ?: return unavailable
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
    ): AlphaOverlayBrokerProtocol.BrokerChatOutcome {
        if (ensureConnected(minOf(timeoutMs, REBIND_WAIT_TIMEOUT_MS)) == null) {
            return AlphaOverlayBrokerProtocol.BrokerChatOutcome.Unavailable(
                "Alpha Core is not connected. Open Alpha Phone to chat.",
            )
        }
        if (session !== ownerSession.value || (session == null && appContext != null)) {
            return AlphaOverlayBrokerProtocol.BrokerChatOutcome.Unavailable("Alpha is still connecting to your account.")
        }
        val askBeforeActing = askBeforeActingProvider()
        val pinned = startFreshConversation || conversationId != null
        val conversationOutcome = trySendViaConversations(
            pinned = pinned,
            session = session,
            prompt = prompt,
            activeContext = activeContext,
            sharedAttachments = sharedAttachments,
            images = images,
            askBeforeActing = askBeforeActing,
            nextSnapId = nextSnapId,
            timeoutMs = timeoutMs,
        )
        if (conversationOutcome != null) {
            return conversationOutcome
        }
        if (pinned) {
            return AlphaOverlayBrokerProtocol.BrokerChatOutcome.Unavailable("Could not open this chat. Try again or start a new one.")
        }
        val frame = AlphaOverlayBrokerProtocol.buildChatRequest(
            callId = nextCallId("chat"),
            prompt = prompt,
            activeContext = activeContext,
            sharedAttachments = sharedAttachments,
            images = images,
            askBeforeActing = askBeforeActing,
        )
        var response = executeRequest(frame, timeoutMs, session = session)
            ?: return AlphaOverlayBrokerProtocol.BrokerChatOutcome.Unavailable(
                "Alpha Core did not respond before timing out.",
            )
        if (shouldRetryTransientChat(response)) {
            awaitTransientRetryBackoff()
            val retryFrame = AlphaOverlayBrokerProtocol.buildChatRequest(
                callId = nextCallId("chat"),
                prompt = prompt,
                activeContext = activeContext,
                sharedAttachments = sharedAttachments,
                images = images,
                askBeforeActing = askBeforeActing,
            )
            response = executeRequest(retryFrame, timeoutMs, session = session)
                ?: return AlphaOverlayBrokerProtocol.BrokerChatOutcome.Unavailable(
                    "Alpha Core did not respond before timing out.",
                )
        }
        return toBrokerChatOutcome(response, nextSnapId)
    }

    private suspend fun trySendViaConversations(
        pinned: Boolean,
        session: ResidentSession?,
        prompt: String,
        activeContext: ActiveAppContext?,
        sharedAttachments: List<String>,
        images: List<AlphaOverlayBrokerProtocol.OverlayImageAttachment>,
        askBeforeActing: Boolean,
        nextSnapId: Int,
        timeoutMs: Long,
    ): AlphaOverlayBrokerProtocol.BrokerChatOutcome? {
        var convId = resolveConversationId(session, minOf(timeoutMs, DEFAULT_TIMEOUT_MS)) ?: return null
        val frame = AlphaOverlayBrokerProtocol.buildConversationMessageRequest(
            callId = nextCallId("msg"),
            conversationId = convId,
            prompt = prompt,
            activeContext = activeContext,
            images = images,
            sharedAttachments = sharedAttachments,
            askBeforeActing = askBeforeActing,
        )
        var response = executeRequest(frame, timeoutMs, session = session)
            ?: return AlphaOverlayBrokerProtocol.BrokerChatOutcome.Unavailable(
                "Alpha Core did not respond before timing out.",
            )
        if (isLegacyRouteUnsupported(response)) {
            if (pinned) return null
            cachedConversation = null
            if (response.status == 404) {
                val refreshed = resolveConversationId(session, minOf(timeoutMs, DEFAULT_TIMEOUT_MS), forceRefresh = true)
                if (refreshed != null && refreshed != convId) {
                    convId = refreshed
                    val retryFrame = AlphaOverlayBrokerProtocol.buildConversationMessageRequest(
                        callId = nextCallId("msg"),
                        conversationId = refreshed,
                        prompt = prompt,
                        activeContext = activeContext,
                        images = images,
                        sharedAttachments = sharedAttachments,
                        askBeforeActing = askBeforeActing,
                    )
                    response = executeRequest(retryFrame, timeoutMs, session = session)
                        ?: return AlphaOverlayBrokerProtocol.BrokerChatOutcome.Unavailable(
                            "Alpha Core did not respond before timing out.",
                        )
                    if (!isLegacyRouteUnsupported(response)) {
                        if (shouldRetryTransientChat(response)) {
                            awaitTransientRetryBackoff()
                            val transientFrame = AlphaOverlayBrokerProtocol.buildConversationMessageRequest(
                                callId = nextCallId("msg"),
                                conversationId = convId,
                                prompt = prompt,
                                activeContext = activeContext,
                                images = images,
                                sharedAttachments = sharedAttachments,
                                askBeforeActing = askBeforeActing,
                            )
                            response = executeRequest(transientFrame, timeoutMs, session = session)
                                ?: return AlphaOverlayBrokerProtocol.BrokerChatOutcome.Unavailable(
                                    "Alpha Core did not respond before timing out.",
                                )
                        }
                        return toBrokerChatOutcome(response, nextSnapId)
                    }
                }
            }
            return null
        }
        if (shouldRetryTransientChat(response)) {
            awaitTransientRetryBackoff()
            if (conversationId == null) {
                convId = resolveConversationId(session, minOf(timeoutMs, DEFAULT_TIMEOUT_MS), forceRefresh = true) ?: convId
            }
            val transientFrame = AlphaOverlayBrokerProtocol.buildConversationMessageRequest(
                callId = nextCallId("msg"),
                conversationId = convId,
                prompt = prompt,
                activeContext = activeContext,
                images = images,
                sharedAttachments = sharedAttachments,
                askBeforeActing = askBeforeActing,
            )
            response = executeRequest(transientFrame, timeoutMs, session = session)
                ?: return AlphaOverlayBrokerProtocol.BrokerChatOutcome.Unavailable(
                    "Alpha Core did not respond before timing out.",
                )
        }
        return toBrokerChatOutcome(response, nextSnapId)
    }

    private suspend fun awaitTransientRetryBackoff() {
        val backoff = transientRetryBackoffMs
        if (backoff > 0L) {
            delay(backoff)
        }
    }

    private fun shouldRetryTransientChat(response: BinderHttpResponse): Boolean {
        if (remoteBroker == null) return false
        if (response.errorCode == null && response.status in 200..299 &&
            AlphaOverlayBrokerProtocol.parseChatResponse(response.bodyUtf8) != null
        ) {
            return false
        }
        return AlphaOverlayBrokerProtocol.isRetryableTransientChatFailure(
            httpStatus = response.status,
            bodyUtf8 = response.bodyUtf8,
            errorCode = response.errorCode,
            errorMessage = response.errorMessage,
        )
    }

    private suspend fun resolveConversationId(session: ResidentSession?, timeoutMs: Long, forceRefresh: Boolean = false): String? {
        if (!forceRefresh) {
            conversationId?.takeIf { it.isNotBlank() }?.let { return it }
        }
        if (!startFreshConversation) {
            val listResp = executeRequest(
                AlphaOverlayBrokerProtocol.buildConversationListRequest(nextCallId("conv-list")),
                timeoutMs,
                session = session,
            ) ?: return null
            if (isLegacyRouteUnsupported(listResp) || listResp.errorCode != null || listResp.status !in 200..299) {
                return null
            }
            AlphaOverlayBrokerProtocol.parseConversationId(listResp.bodyUtf8)?.let { existing ->
                cachedConversation = session to existing
                return existing
            }
        }
        val createResp = executeRequest(
            AlphaOverlayBrokerProtocol.buildConversationCreateRequest(nextCallId("conv-new")),
            timeoutMs,
            session = session,
        ) ?: return null
        if (createResp.errorCode != null || createResp.status !in 200..299) {
            return null
        }
        val created = AlphaOverlayBrokerProtocol.parseConversationId(createResp.bodyUtf8)
        if (!created.isNullOrBlank()) {
            cachedConversation = session to created
            startFreshConversation = false
        }
        return created
    }

    private fun isLegacyRouteUnsupported(response: BinderHttpResponse): Boolean {
        val code = response.errorCode.orEmpty().uppercase()
        return response.status == 404 || response.status == 405 || code == "ROUTE_REFUSED" || code == "ROUTEREFUSED"
    }

    private fun toBrokerChatOutcome(
        response: BinderHttpResponse,
        nextSnapId: Int,
    ): AlphaOverlayBrokerProtocol.BrokerChatOutcome {
        if (response.errorCode != null) {
            val detail = AlphaOverlayBrokerProtocol.formatBrokerErrorMessage(
                errorCode = response.errorCode,
                errorMessage = response.errorMessage,
                fallback = "Alpha Core could not complete the request.",
            )
            val action = AlphaOverlayBrokerProtocol.classifyChatFailureAction(response.status, response.bodyUtf8, detail)
            return AlphaOverlayBrokerProtocol.BrokerChatOutcome.Failed(response.status, detail, action)
        }
        if (response.status !in 200..299) {
            val message = AlphaOverlayBrokerProtocol.formatChatFailureMessage(response.status, response.bodyUtf8)
            val action = AlphaOverlayBrokerProtocol.classifyChatFailureAction(response.status, response.bodyUtf8, message)
            return AlphaOverlayBrokerProtocol.BrokerChatOutcome.Failed(response.status, message, action)
        }
        val parsed = AlphaOverlayBrokerProtocol.parseChatResponse(response.bodyUtf8, nextSnapId)
            ?: run {
                val message = AlphaOverlayBrokerProtocol.formatChatFailureMessage(response.status, response.bodyUtf8)
                val action = AlphaOverlayBrokerProtocol.classifyChatFailureAction(response.status, response.bodyUtf8, message)
                return AlphaOverlayBrokerProtocol.BrokerChatOutcome.Failed(response.status, message, action)
            }
        return AlphaOverlayBrokerProtocol.BrokerChatOutcome.Success(parsed)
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
        val entries = window.digest(isDeviceLocked(), isUserUnlocked())
            ?: return AlphaOverlayBrokerProtocol.BrokerNotificationsFeedOutcome.Failed(200, "Could not read notifications.")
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

    private fun isDeviceLocked(): Boolean = runCatching {
        val km = appContext?.getSystemService(KeyguardManager::class.java)
        resolveDeviceLocked(km?.isKeyguardLocked, km?.isDeviceLocked)
    }.getOrDefault(true)

    private fun isUserUnlocked(): Boolean = runCatching {
        val um = appContext?.getSystemService(UserManager::class.java)
        resolveUserUnlocked(um?.isUserUnlocked)
    }.getOrDefault(false)

    private suspend fun executeRequest(
        frame: AlphaOverlayBrokerProtocol.BrokerRequestFrame,
        timeoutMs: Long,
        allowDeadRebindRetry: Boolean = true,
        session: ResidentSession? = ownerSession.value,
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
            val transacted = binderTransport.sendRequest(broker, scoped) { response ->
                deferred.complete(response)
            }
            if (!transacted) {
                return@withContext null
            }
        } catch (_: DeadObjectException) {
            recoverDeadBinding(broker)
            if (session == null && allowDeadRebindRetry && wantsBinding.get()) {
                return@withContext executeRequest(frame, timeoutMs, allowDeadRebindRetry = false)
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
            if (!ai.alphacompute.nativeapp.common.ipc.AlphaCrossAppIntents.hasTrustedCore(appContext)) return false
            val intent = Intent(AlphaOverlayBrokerProtocol.ACTION_AGENT_BROKER).apply {
                setPackage(AlphaOverlayBrokerProtocol.CORE_PACKAGE)
            }
            return appContext.bindService(intent, connection, Context.BIND_AUTO_CREATE)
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

        internal fun resolveDeviceLocked(keyguardLocked: Boolean?, deviceLocked: Boolean?): Boolean {
            if (keyguardLocked == null && deviceLocked == null) return true
            return keyguardLocked == true || deviceLocked == true
        }

        internal fun resolveUserUnlocked(userUnlocked: Boolean?): Boolean = userUnlocked == true
    }
}
