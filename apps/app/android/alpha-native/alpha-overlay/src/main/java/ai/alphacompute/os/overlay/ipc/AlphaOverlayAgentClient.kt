package ai.alphacompute.os.overlay.ipc

import ai.alphacompute.os.overlay.model.ActiveAppContext
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.RemoteException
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
        timeoutMs: Long = AlphaOverlayAgentClient.CHAT_TIMEOUT_MS,
    ): AlphaOverlayBrokerProtocol.BrokerChatOutcome
}

/**
 * Live Binder IPC client for `ai.alphacompute.ipc.ACTION_AGENT_BROKER` (`IAlphaAgentBroker`).
 *
 * Implements wire-exact `IAlphaAgentBroker.request(...)` + `IAlphaRequestCallback` Binder
 * transaction framing for `/api/chat`, `/api/alpha/control/{state,stop}`,
 * `/api/alpha-control/interrupt`, and `/api/alpha/notifications/status`.
 */
class AlphaOverlayAgentClient(
    context: Context,
) : OverlayChatTransport {
    private val appContext: Context = context.applicationContext
    private val bound = AtomicBoolean(false)
    @Volatile
    private var remoteBroker: IBinder? = null

    private val _connected = MutableStateFlow(false)
    val connected: StateFlow<Boolean> = _connected.asStateFlow()

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            remoteBroker = service
            _connected.value = service != null
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            remoteBroker = null
            _connected.value = false
        }

        override fun onBindingDied(name: ComponentName?) {
            remoteBroker = null
            _connected.value = false
        }

        override fun onNullBinding(name: ComponentName?) {
            remoteBroker = null
            _connected.value = false
        }
    }

    /** Attempts to bind to the resident `IAlphaAgentBroker` service; silent no-op if unavailable. */
    fun bind(): Boolean {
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
                _connected.value = false
            }
            ok
        } catch (_: SecurityException) {
            bound.set(false)
            _connected.value = false
            false
        } catch (_: RuntimeException) {
            bound.set(false)
            _connected.value = false
            false
        }
    }

    /** Unbinds cleanly when the overlay Activity stops. */
    fun unbind() {
        if (bound.compareAndSet(true, false)) {
            try {
                appContext.unbindService(connection)
            } catch (_: IllegalArgumentException) {
                // Already unbound by system.
            } catch (_: RuntimeException) {
                // Best-effort cleanup.
            }
        }
        remoteBroker = null
        _connected.value = false
    }

    /** Polls `GET /api/alpha/control/state` over Binder; returns null when broker is absent. */
    suspend fun fetchControlState(
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    ): AlphaOverlayBrokerProtocol.BrokerControlSnapshot? {
        val frame = AlphaOverlayBrokerProtocol.buildControlStateRequest(nextCallId("state"))
        val response = executeRequest(frame, timeoutMs) ?: return null
        if (response.status !in 200..299 || response.bodyUtf8.isBlank()) return null
        return AlphaOverlayBrokerProtocol.parseControlStateResponse(response.bodyUtf8)
    }

    /**
     * Dispatches instant kill-switch stop over Binder (`/api/alpha/control/stop` and
     * `/api/alpha-control/interrupt`). Returns true when the resident broker acknowledged stop.
     */
    suspend fun sendControlStop(
        reason: String = AlphaOverlayBrokerProtocol.DEFAULT_STOP_REASON,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    ): Boolean {
        val stopFrame = AlphaOverlayBrokerProtocol.buildControlStopRequest(nextCallId("stop"), reason)
        val stopResult = executeRequest(stopFrame, timeoutMs)

        val interruptFrame = AlphaOverlayBrokerProtocol.buildControlInterruptRequest(nextCallId("int"), reason)
        val interruptResult = executeRequest(interruptFrame, timeoutMs)

        return (stopResult?.status in 200..299) || (interruptResult?.status in 200..299)
    }

    /**
     * Dispatches owner resume-after-takeover over Binder (`POST /api/alpha/control/lease` with
     * `resumeTakeover=true`). Returns true only when the resident agent accepted resume.
     */
    suspend fun sendControlResume(
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    ): Boolean {
        val frame = AlphaOverlayBrokerProtocol.buildControlResumeRequest(nextCallId("resume"))
        val response = executeRequest(frame, timeoutMs) ?: return false
        return response.status in 200..299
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
            val detail = response.errorMessage?.takeIf { it.isNotBlank() }
                ?: "Alpha Core rejected the request (${response.errorCode})."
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

    /** Polls `GET /api/alpha/notifications/status` over Binder; returns null when broker is absent. */
    suspend fun fetchNotificationsStatus(
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    ): AlphaOverlayBrokerProtocol.BrokerNotificationsStatus? {
        val frame = AlphaOverlayBrokerProtocol.buildNotificationsStatusRequest(nextCallId("notif"))
        val response = executeRequest(frame, timeoutMs) ?: return null
        if (response.status !in 200..299 || response.bodyUtf8.isBlank()) return null
        return AlphaOverlayBrokerProtocol.parseNotificationsStatusResponse(response.bodyUtf8)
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
                        if (total > MAX_READ_BYTES) break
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
        const val DEFAULT_TIMEOUT_MS: Long = 2_000L
        const val CHAT_TIMEOUT_MS: Long = 20_000L
        private const val MAX_READ_BYTES: Int = 512 * 1024
    }
}
