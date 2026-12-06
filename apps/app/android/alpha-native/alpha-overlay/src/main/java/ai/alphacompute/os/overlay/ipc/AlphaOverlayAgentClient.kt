package ai.alphacompute.os.overlay.ipc

import ai.alphacompute.os.overlay.model.ActiveAppContext
import android.app.KeyguardManager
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
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Transport seam for live `/api/chat` requests from Ask Alpha to Alpha Core. */
interface OverlayChatTransport {
    suspend fun sendChat(
        prompt: String,
        activeContext: ActiveAppContext? = null,
        sharedAttachments: List<String> = emptyList(),
        nextSnapId: Int = 1,
        timeoutMs: Long = AlphaOverlayBrokerProtocol.CHAT_TIMEOUT_MS,
    ): AlphaOverlayBrokerProtocol.BrokerChatOutcome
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
class AlphaOverlayAgentClient(
    context: Context,
) : OverlayChatTransport, OverlayHudTransport {
    private val appContext: Context = context.applicationContext
    private val bindLock = Any()
    private val bound = AtomicBoolean(false)
    @Volatile
    private var remoteBroker: IBinder? = null

    private val _connected = MutableStateFlow(false)
    val connected: StateFlow<Boolean> = _connected.asStateFlow()

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            synchronized(bindLock) {
                if (bound.get() && service != null) {
                    remoteBroker = service
                    _connected.value = true
                } else {
                    remoteBroker = null
                    _connected.value = false
                }
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            synchronized(bindLock) {
                remoteBroker = null
                _connected.value = false
            }
        }

        override fun onBindingDied(name: ComponentName?) {
            releaseDeadBinding()
        }

        override fun onNullBinding(name: ComponentName?) {
            releaseDeadBinding()
        }
    }

    private fun releaseDeadBinding() {
        synchronized(bindLock) {
            if (bound.compareAndSet(true, false)) {
                try {
                    appContext.unbindService(connection)
                } catch (_: IllegalArgumentException) {
                } catch (_: RuntimeException) {
                }
            }
            remoteBroker = null
            _connected.value = false
        }
    }

    /** Attempts to bind to the resident `IAlphaAgentBroker` service; silent no-op if unavailable. */
    fun bind(): Boolean {
        synchronized(bindLock) {
            if (!bound.compareAndSet(false, true)) {
                return _connected.value
            }
            val intent = Intent(AlphaOverlayBrokerProtocol.ACTION_AGENT_BROKER).apply {
                setPackage(AlphaOverlayBrokerProtocol.CORE_PACKAGE)
            }
            return try {
                val ok = appContext.bindService(intent, connection, Context.BIND_AUTO_CREATE)
                if (!ok) {
                    bound.set(false)
                    remoteBroker = null
                    _connected.value = false
                }
                ok
            } catch (_: SecurityException) {
                bound.set(false)
                remoteBroker = null
                _connected.value = false
                false
            } catch (_: RuntimeException) {
                bound.set(false)
                remoteBroker = null
                _connected.value = false
                false
            }
        }
    }

    /** Unbinds cleanly when the overlay Activity stops. */
    fun unbind() {
        releaseDeadBinding()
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
        if (remoteBroker == null) {
            return AlphaOverlayBrokerProtocol.BrokerControlActionOutcome.Unavailable(
                "Alpha Core is not connected.",
            )
        }
        val stopFrame = AlphaOverlayBrokerProtocol.buildControlStopRequest(nextCallId("stop"), reason)
        val response = executeRequest(stopFrame, timeoutMs)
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

    /**
     * Dispatches owner resume-after-takeover over Binder (`POST /api/alpha/control/lease` with
     * `{"resumeTakeover":true}`). Returns Accepted only when the resident agent accepted resume.
     */
    override suspend fun sendControlResume(
        timeoutMs: Long,
    ): AlphaOverlayBrokerProtocol.BrokerControlActionOutcome {
        if (remoteBroker == null) {
            return AlphaOverlayBrokerProtocol.BrokerControlActionOutcome.Unavailable(
                "Alpha Core is not connected. Cannot resume session.",
            )
        }
        val frame = AlphaOverlayBrokerProtocol.buildControlResumeRequest(nextCallId("resume"))
        val response = executeRequest(frame, timeoutMs)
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

    /** Dispatches a live `POST /api/chat` request over `IAlphaAgentBroker`; never fakes replies. */
    override suspend fun sendChat(
        prompt: String,
        activeContext: ActiveAppContext?,
        sharedAttachments: List<String>,
        nextSnapId: Int,
        timeoutMs: Long,
    ): AlphaOverlayBrokerProtocol.BrokerChatOutcome {
        if (remoteBroker == null) {
            return AlphaOverlayBrokerProtocol.BrokerChatOutcome.Unavailable(
                "Alpha Core is not connected. Open Alpha Phone to chat.",
            )
        }
        val frame = AlphaOverlayBrokerProtocol.buildChatRequest(
            callId = nextCallId("chat"),
            prompt = prompt,
            activeContext = activeContext,
            sharedAttachments = sharedAttachments,
        )
        val response = executeRequest(frame, timeoutMs)
            ?: return AlphaOverlayBrokerProtocol.BrokerChatOutcome.Unavailable(
                "Alpha Core did not respond before timing out.",
            )
        if (response.errorCode != null) {
            val detail = AlphaOverlayBrokerProtocol.formatBrokerErrorMessage(
                errorCode = response.errorCode,
                errorMessage = response.errorMessage,
                fallback = "Alpha Core could not complete the request.",
            )
            return AlphaOverlayBrokerProtocol.BrokerChatOutcome.Failed(response.status, detail)
        }
        if (response.status !in 200..299) {
            return AlphaOverlayBrokerProtocol.BrokerChatOutcome.Failed(
                response.status,
                "Alpha Core returned HTTP ${response.status}.",
            )
        }
        val parsed = AlphaOverlayBrokerProtocol.parseChatResponse(response.bodyUtf8, nextSnapId)
            ?: return AlphaOverlayBrokerProtocol.BrokerChatOutcome.Failed(
                response.status,
                "Alpha Core returned an empty response.",
            )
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
        if (remoteBroker == null) {
            return AlphaOverlayBrokerProtocol.BrokerNotificationsFeedOutcome.Unavailable(
                "Alpha Core is not connected.",
            )
        }
        val frame = AlphaOverlayBrokerProtocol.buildNotificationsFeedRequest(nextCallId("notif"), limit)
        val response = executeRequest(frame, timeoutMs)
            ?: return AlphaOverlayBrokerProtocol.BrokerNotificationsFeedOutcome.Unavailable(
                "Alpha Core did not respond before timing out.",
            )
        if (response.errorCode != null) {
            val detail = AlphaOverlayBrokerProtocol.formatBrokerErrorMessage(
                errorCode = response.errorCode,
                errorMessage = response.errorMessage,
                fallback = "Could not load notifications from Alpha Core.",
            )
            return AlphaOverlayBrokerProtocol.BrokerNotificationsFeedOutcome.Failed(response.status, detail)
        }
        if (response.status == 503) {
            return AlphaOverlayBrokerProtocol.BrokerNotificationsFeedOutcome.Failed(
                503,
                "Notification inbox is starting up.",
            )
        }
        if (response.status !in 200..299) {
            return AlphaOverlayBrokerProtocol.BrokerNotificationsFeedOutcome.Failed(
                response.status,
                "Notification feed returned HTTP ${response.status}.",
            )
        }
        val entries = AlphaOverlayBrokerProtocol.parseNotificationsFeedResponse(
            rawJson = response.bodyUtf8,
            nowMs = System.currentTimeMillis(),
            deviceLocked = isDeviceLocked(),
            userUnlocked = isUserUnlocked(),
        ) ?: return AlphaOverlayBrokerProtocol.BrokerNotificationsFeedOutcome.Failed(
            response.status,
            "Notification feed returned an unexpected payload.",
        )
        return AlphaOverlayBrokerProtocol.BrokerNotificationsFeedOutcome.Loaded(entries)
    }

    /** Resolves a human-readable app label from Android's real `PackageManager`. */
    fun resolveInstalledAppLabel(packageName: String): String? {
        if (packageName.isBlank()) return null
        return runCatching {
            val pm = appContext.packageManager
            val info = pm.getApplicationInfo(packageName, 0)
            pm.getApplicationLabel(info)?.toString()?.takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    private fun isDeviceLocked(): Boolean = runCatching {
        val km = appContext.getSystemService(KeyguardManager::class.java)
        resolveDeviceLocked(km?.isKeyguardLocked, km?.isDeviceLocked)
    }.getOrDefault(true)

    private fun isUserUnlocked(): Boolean = runCatching {
        val um = appContext.getSystemService(UserManager::class.java)
        resolveUserUnlocked(um?.isUserUnlocked)
    }.getOrDefault(false)

    private suspend fun executeRequest(
        frame: AlphaOverlayBrokerProtocol.BrokerRequestFrame,
        timeoutMs: Long,
    ): BinderHttpResponse? = withContext(Dispatchers.IO) {
        val broker = remoteBroker ?: return@withContext null
        val deferred = CompletableDeferred<BinderHttpResponse?>()

        val callback = object : Binder() {
            override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                return when (code) {
                    INTERFACE_TRANSACTION -> {
                        reply?.writeString(AlphaOverlayBrokerProtocol.REQUEST_CALLBACK_DESCRIPTOR)
                        true
                    }
                    AlphaOverlayBrokerProtocol.CALLBACK_ON_RESPONSE -> {
                        data.enforceInterface(AlphaOverlayBrokerProtocol.REQUEST_CALLBACK_DESCRIPTOR)
                        data.readString() // callId
                        val status = data.readInt()
                        val inlineBytes = data.createByteArray()
                        val pfd = if (data.readInt() != 0) {
                            ParcelFileDescriptor.CREATOR.createFromParcel(data)
                        } else {
                            null
                        }
                        val bodyBytes = readResponseBytes(inlineBytes, pfd)
                        deferred.complete(
                            BinderHttpResponse(
                                status = status,
                                bodyUtf8 = bodyBytes.toString(StandardCharsets.UTF_8),
                            ),
                        )
                        true
                    }
                    AlphaOverlayBrokerProtocol.CALLBACK_ON_ERROR -> {
                        data.enforceInterface(AlphaOverlayBrokerProtocol.REQUEST_CALLBACK_DESCRIPTOR)
                        data.readString()
                        val failCode = data.readString().orEmpty()
                        val message = data.readString().orEmpty()
                        deferred.complete(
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
        try {
            data.writeInterfaceToken(AlphaOverlayBrokerProtocol.BROKER_DESCRIPTOR)
            data.writeString(frame.callId)
            data.writeString(frame.method)
            data.writeString(frame.path)
            data.writeByteArray(frame.inlineBody)
            data.writeInt(0) // bodyFd = null (inline payload)
            data.writeString(frame.headersJson)
            data.writeStrongBinder(callback)

            val transacted = broker.transact(
                AlphaOverlayBrokerProtocol.TRANSACTION_REQUEST,
                data,
                reply,
                0,
            )
            if (!transacted) {
                return@withContext null
            }
            reply.readException()
        } catch (_: DeadObjectException) {
            synchronized(bindLock) {
                if (remoteBroker === broker) {
                    remoteBroker = null
                    _connected.value = false
                }
            }
            return@withContext null
        } catch (_: RemoteException) {
            return@withContext null
        } catch (_: SecurityException) {
            return@withContext null
        } catch (_: RuntimeException) {
            return@withContext null
        } finally {
            data.recycle()
            reply.recycle()
        }

        withTimeoutOrNull(timeoutMs) { deferred.await() }
    }

    private fun readResponseBytes(
        inlineBytes: ByteArray?,
        pfd: ParcelFileDescriptor?,
    ): ByteArray {
        if (pfd != null) {
            return try {
                ParcelFileDescriptor.AutoCloseInputStream(pfd).use { input ->
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(4096)
                    var total = 0
                    while (true) {
                        val read = input.read(buf)
                        if (read <= 0) break
                        total += read
                        if (total > MAX_READ_BYTES) return ByteArray(0)
                        out.write(buf, 0, read)
                    }
                    out.toByteArray()
                }
            } catch (_: Exception) {
                inlineBytes ?: ByteArray(0)
            }
        }
        return inlineBytes ?: ByteArray(0)
    }

    private fun nextCallId(prefix: String): String =
        "overlay-$prefix-${UUID.randomUUID().toString().take(8)}"

    private data class BinderHttpResponse(
        val status: Int,
        val bodyUtf8: String,
        val errorCode: String? = null,
        val errorMessage: String? = null,
    )

    companion object {
        const val DEFAULT_TIMEOUT_MS: Long = AlphaOverlayBrokerProtocol.DEFAULT_TIMEOUT_MS
        const val CHAT_TIMEOUT_MS: Long = AlphaOverlayBrokerProtocol.CHAT_TIMEOUT_MS
        private const val MAX_READ_BYTES: Int = 512 * 1024

        internal fun resolveDeviceLocked(keyguardLocked: Boolean?, deviceLocked: Boolean?): Boolean {
            if (keyguardLocked == null && deviceLocked == null) return true
            return keyguardLocked == true || deviceLocked == true
        }

        internal fun resolveUserUnlocked(userUnlocked: Boolean?): Boolean = userUnlocked == true
    }
}
