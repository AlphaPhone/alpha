package ai.alphacompute.os.settings.bridge

import ai.alphacompute.ipc.AlphaIpcContract
import ai.alphacompute.ipc.IAlphaAgentBroker
import ai.alphacompute.ipc.IAlphaCloudCallback
import ai.alphacompute.ipc.IAlphaEventCallback
import ai.alphacompute.ipc.IAlphaPlatformBroker
import ai.alphacompute.ipc.PfdStreams
import ai.alphacompute.nativeapp.common.ipc.AndroidBinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.BinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.BrokerRequestFrame
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.nativeapp.common.ipc.forSession
import ai.alphacompute.os.settings.account.AccountBillingController
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.Uri
import android.os.IBinder
import android.os.ParcelFileDescriptor
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.CopyOnWriteArraySet
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

data class SettingsBrokerReply(
    val status: Int = 0,
    val body: String = "",
    val errorCode: String? = null,
    val errorMessage: String? = null,
) {
    val isSuccess: Boolean
        get() = errorCode == null && status in 200..299

    val isPolicyDenied: Boolean
        get() = errorCode == AlphaIpcContract.CLOUD_NOT_LISTED ||
            errorCode == AlphaIpcContract.FAIL_ROUTE_REFUSED ||
            errorCode == AlphaIpcContract.FAIL_UNAUTHORIZED

    val isUnauthorized: Boolean
        get() = status == 401 ||
            errorCode == "credential-invalid" ||
            errorCode == "unauthenticated" ||
            errorCode == "sign-in-required"
}

data class CorePluginReply(
    val ok: Boolean,
    val result: SettingsJsonValue.Obj? = null,
    val errorCode: String? = null,
    val errorMessage: String? = null,
    val disconnected: Boolean = false,
)

interface SettingsPlatformBridge {
    val isPlatformConnected: Boolean
    val residentSession: StateFlow<ResidentSession?>

    fun start()
    fun close()

    suspend fun agentRequest(
        session: ResidentSession,
        method: String,
        path: String,
        bodyJson: String? = null,
        timeoutMs: Long = 8_000L,
    ): SettingsBrokerReply

    suspend fun agentLifecycle(command: String): SettingsBrokerReply =
        SettingsBrokerReply(
            status = 0,
            errorCode = "unsupported",
            errorMessage = "Agent lifecycle command is not configured.",
        )

    suspend fun agentStatusJson(): String? = null

    fun reconnectAgent() = Unit

    suspend fun cloudRequest(
        method: String,
        path: String,
        queryJson: String = "{}",
        headersJson: String = "{}",
        bodyJson: String? = null,
        expectedCredentialId: String? = null,
        timeoutMs: Long = 12_000L,
    ): SettingsBrokerReply

    suspend fun signInCall(method: String, argsJson: String = "{}"): String?

    suspend fun corePluginCall(pluginName: String, method: String, argsJson: String = "{}"): CorePluginReply

    suspend fun setAgentGoogleConsent(gmailChanges: Boolean, calendarEdits: Boolean): Boolean

    suspend fun setAgentGoogleConsentForAccount(
        expectedCredentialId: String, gmailChanges: Boolean, calendarEdits: Boolean, driveChanges: Boolean,
    ): Boolean = false

    suspend fun diagnosticsFactsJson(): String?

    fun openExternalUrl(url: String): Boolean

    fun observePlatformEvents(listener: (eventName: String, payloadJson: String) -> Unit): () -> Unit
}

class AndroidSettingsPlatformBridge(
    context: Context,
    private val agentProbe: BinderBrokerProbe = AndroidBinderBrokerProbe(context.applicationContext),
) : SettingsPlatformBridge {
    private val appContext = context.applicationContext
    private val eventListeners = CopyOnWriteArraySet<(String, String) -> Unit>()
    private val bindLock = Any()

    @Volatile
    private var platformBroker: IAlphaPlatformBroker? = null

    @Volatile
    private var platformBound: Boolean = false

    @Volatile
    private var agentLifecycleBroker: IAlphaAgentBroker? = null

    @Volatile
    private var agentLifecycleBound: Boolean = false

    @Volatile
    private var agentStarted: Boolean = false

    @Volatile
    private var closed: Boolean = false

    private var connectSignal: CompletableDeferred<IAlphaPlatformBroker?> = CompletableDeferred()
    private var agentConnectSignal: CompletableDeferred<IAlphaAgentBroker?> = CompletableDeferred()

    override val isPlatformConnected: Boolean
        get() = platformBroker != null

    override val residentSession get() = agentProbe.ownerSession

    private val platformEventCallback = object : IAlphaEventCallback.Stub() {
        override fun onEvent(subId: String?, index: Long, eventJson: String?) {
            val name = subId ?: return
            val payload = eventJson ?: "{}"
            for (listener in eventListeners) {
                runCatching { listener(name, payload) }
            }
        }

        override fun onEnd(subId: String?, kind: String?, failCode: String?) {
        }
    }

    private val platformConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val proxy = IAlphaPlatformBroker.Stub.asInterface(service)
            platformBroker = proxy
            if (proxy != null) {
                runCatching { proxy.registerSignInObserver(platformEventCallback) }
            }
            synchronized(bindLock) {
                if (!connectSignal.isCompleted) {
                    connectSignal.complete(proxy)
                }
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            platformBroker = null
            resetConnectSignal()
        }

        override fun onBindingDied(name: ComponentName?) {
            unbindPlatformBroker()
            resetConnectSignal()
        }

        override fun onNullBinding(name: ComponentName?) {
            unbindPlatformBroker()
            synchronized(bindLock) {
                if (!connectSignal.isCompleted) {
                    connectSignal.complete(null)
                }
            }
        }
    }

    private val agentLifecycleConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val proxy = IAlphaAgentBroker.Stub.asInterface(service)
            agentLifecycleBroker = proxy
            synchronized(bindLock) {
                if (!agentConnectSignal.isCompleted) {
                    agentConnectSignal.complete(proxy)
                }
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            agentLifecycleBroker = null
            resetAgentConnectSignal()
        }

        override fun onBindingDied(name: ComponentName?) {
            unbindAgentLifecycleBroker()
            resetAgentConnectSignal()
        }

        override fun onNullBinding(name: ComponentName?) {
            unbindAgentLifecycleBroker()
            synchronized(bindLock) {
                if (!agentConnectSignal.isCompleted) {
                    agentConnectSignal.complete(null)
                }
            }
        }
    }

    override fun start() {
        if (closed) return
        ensureAgentBound()
        ensureAgentLifecycleBound()
        ensurePlatformBound()
    }

    override fun close() {
        closed = true
        eventListeners.clear()
        unbindPlatformBroker()
        unbindAgentLifecycleBroker()
        if (agentStarted) {
            runCatching { agentProbe.unbind() }
            agentStarted = false
        }
    }

    override fun reconnectAgent() {
        if (closed) return
        unbindAgentLifecycleBroker()
        resetAgentConnectSignal()
        if (agentStarted) {
            runCatching { agentProbe.unbind() }
            agentStarted = false
        }
        ensureAgentBound()
        ensureAgentLifecycleBound()
    }

    override suspend fun agentLifecycle(command: String): SettingsBrokerReply = withContext(Dispatchers.IO) {
        val broker = awaitAgentLifecycleBroker(2_000L)
            ?: return@withContext SettingsBrokerReply(
                status = 0,
                errorCode = "disconnected",
                errorMessage = "Alpha service is not connected.",
            )
        try {
            val raw = broker.lifecycleCommand(command).orEmpty()
            SettingsBrokerReply(status = 200, body = raw)
        } catch (denied: SecurityException) {
            SettingsBrokerReply(
                status = 403,
                errorCode = AlphaIpcContract.FAIL_UNAUTHORIZED,
                errorMessage = denied.message ?: "Agent lifecycle command not permitted.",
            )
        } catch (failed: Exception) {
            SettingsBrokerReply(
                status = 0,
                errorCode = "broker-error",
                errorMessage = failed.message ?: "Agent lifecycle command failed.",
            )
        }
    }

    override suspend fun agentStatusJson(): String? = withContext(Dispatchers.IO) {
        val broker = awaitAgentLifecycleBroker(1_500L) ?: return@withContext null
        runCatching { broker.getStatusJson() }.getOrNull()
    }

    override suspend fun agentRequest(
        session: ResidentSession,
        method: String,
        path: String,
        bodyJson: String?,
        timeoutMs: Long,
    ): SettingsBrokerReply = withContext(Dispatchers.IO) {
        ensureAgentBound()
        val response = runCatching {
            agentProbe.forSession(session).request(
                frame = BrokerRequestFrame(
                    callId = "settings-agent-${UUID.randomUUID()}",
                    method = method,
                    path = path,
                    bodyJson = bodyJson,
                ),
                timeoutMs = timeoutMs,
            )
        }.getOrNull()
        if (response == null) {
            SettingsBrokerReply(
                status = 0,
                body = "",
                errorCode = "disconnected",
                errorMessage = "Alpha service is not connected.",
            )
        } else {
            SettingsBrokerReply(
                status = response.status,
                body = response.bodyJson,
                errorCode = response.errorCode,
                errorMessage = response.errorMessage,
            )
        }
    }

    override suspend fun cloudRequest(
        method: String,
        path: String,
        queryJson: String,
        headersJson: String,
        bodyJson: String?,
        expectedCredentialId: String?,
        timeoutMs: Long,
    ): SettingsBrokerReply = withContext(Dispatchers.IO) {
        val broker = awaitPlatformBroker(2_000L)
            ?: return@withContext SettingsBrokerReply(
                status = 0,
                errorCode = "disconnected",
                errorMessage = "Alpha service is not connected.",
            )
        val binding = cloudBinding(method, path, expectedCredentialId)
            ?: return@withContext SettingsBrokerReply(errorCode = "sign-in-required")
        val callId = "settings-cloud-${UUID.randomUUID()}"
        val deferred = CompletableDeferred<SettingsBrokerReply>()
        val callback = object : IAlphaCloudCallback.Stub() {
            override fun onResponse(
                responseCallId: String?,
                status: Int,
                responseHeadersJson: String?,
                inlineBody: ByteArray?,
                bodyFd: ParcelFileDescriptor?,
            ) {
                val decoded = runCatching {
                    val bytes = PfdStreams.unpack(inlineBody, bodyFd, AlphaIpcContract.MAX_PFD_BODY_BYTES)
                    String(bytes, StandardCharsets.UTF_8)
                }.getOrElse {
                    runCatching { bodyFd?.close() }
                    ""
                }
                deferred.complete(
                    SettingsBrokerReply(
                        status = status,
                        body = decoded,
                    ),
                )
            }

            override fun onError(errorCallId: String?, failureCode: String?, message: String?) {
                deferred.complete(
                    SettingsBrokerReply(
                        status = 0,
                        errorCode = failureCode ?: "error",
                        errorMessage = message ?: failureCode ?: "Cloud request failed.",
                    ),
                )
            }
        }
        val bodyBytes = encodeOptionalCloudBody(bodyJson)
        val packed = runCatching {
            PfdStreams.pack(bodyBytes, AlphaIpcContract.MAX_PFD_BODY_BYTES)
        }.getOrNull()
            ?: return@withContext SettingsBrokerReply(
                status = 0,
                errorCode = "body-too-large",
                errorMessage = "Request body could not be encoded for IPC.",
            )
        val invokeFailure = runCatching {
            packed.use { payload ->
                broker.cloudRequest(
                    callId,
                    method,
                    path,
                    queryJson,
                    headersJson,
                    payload.inlineBody(),
                    payload.bodyFd(),
                    binding.key,
                    binding.session,
                    callback,
                )
            }
        }.exceptionOrNull()
        if (invokeFailure != null) {
            return@withContext SettingsBrokerReply(
                status = 0,
                errorCode = "broker-error",
                errorMessage = invokeFailure.message ?: "Platform broker rejected cloud request.",
            )
        }
        withTimeoutOrNull(timeoutMs) { deferred.await() }
            ?: SettingsBrokerReply(
                status = 0,
                errorCode = "timeout",
                errorMessage = "Alpha Cloud request timed out.",
            )
    }

    override suspend fun signInCall(method: String, argsJson: String): String? = withContext(Dispatchers.IO) {
        val broker = awaitPlatformBroker(2_000L) ?: return@withContext null
        runCatching { broker.signInCall(method, argsJson) }.getOrNull()
    }

    override suspend fun corePluginCall(
        pluginName: String,
        method: String,
        argsJson: String,
    ): CorePluginReply = withContext(Dispatchers.IO) {
        val broker = awaitPlatformBroker(2_000L)
            ?: return@withContext CorePluginReply(
                ok = false,
                errorCode = "DISCONNECTED",
                errorMessage = "Alpha service is not connected.",
                disconnected = true,
            )
        val raw = runCatching { broker.corePluginCall(pluginName, method, argsJson) }.getOrElse { error ->
            return@withContext CorePluginReply(
                ok = false,
                errorCode = "BROKER_ERROR",
                errorMessage = error.message ?: "Core plugin call failed.",
            )
        }
        parseCorePluginEnvelope(raw)
    }

    override suspend fun setAgentGoogleConsent(gmailChanges: Boolean, calendarEdits: Boolean): Boolean =
        withContext(Dispatchers.IO) {
            val broker = awaitPlatformBroker(2_000L) ?: return@withContext false
            val direct = runCatching { broker.setAgentGoogleConsent(gmailChanges, calendarEdits) }.getOrNull()
            if (direct == true) return@withContext true
            val payload = SettingsJson.obj(
                "gmailChanges" to gmailChanges.toString(),
                "calendarEdits" to calendarEdits.toString(),
            )
            val fallback = runCatching {
                broker.corePluginCall("AlphaDevice", "setAgentGoogleConsent", payload)
            }.getOrNull()
            parseCorePluginEnvelope(fallback).ok
        }

    override suspend fun setAgentGoogleConsentForAccount(
        expectedCredentialId: String, gmailChanges: Boolean, calendarEdits: Boolean, driveChanges: Boolean,
    ): Boolean = withContext(Dispatchers.IO) {
        if (expectedCredentialId.isBlank()) return@withContext false
        val broker = awaitPlatformBroker(2_000L) ?: return@withContext false
        runCatching {
            broker.setAgentGoogleConsentForAccount(expectedCredentialId, gmailChanges, calendarEdits, driveChanges)
        }.getOrDefault(false)
    }

    override suspend fun diagnosticsFactsJson(): String? = withContext(Dispatchers.IO) {
        val broker = awaitPlatformBroker(2_000L) ?: return@withContext null
        runCatching { broker.diagnosticsFactsJson() }.getOrNull()
    }

    override fun openExternalUrl(url: String): Boolean {
        val parsed = runCatching { Uri.parse(url) }.getOrNull() ?: return false
        if (!"https".equals(parsed.scheme, ignoreCase = true) || parsed.host.isNullOrBlank()) {
            return false
        }
        val intent = Intent(Intent.ACTION_VIEW, parsed)
            .addCategory(Intent.CATEGORY_BROWSABLE)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching {
            appContext.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    override fun observePlatformEvents(listener: (eventName: String, payloadJson: String) -> Unit): () -> Unit {
        eventListeners.add(listener)
        return { eventListeners.remove(listener) }
    }

    private fun ensureAgentBound() {
        if (agentStarted || closed) return
        agentStarted = true
        runCatching {
            agentProbe.tryBind(
                onConnected = {},
                onDisconnected = {},
            )
        }
    }

    private fun ensureAgentLifecycleBound(): Boolean {
        if (closed) return false
        if (agentLifecycleBroker != null) return true
        if (agentLifecycleBound) return true
        val intent = Intent(AlphaIpcContract.ACTION_AGENT_BROKER)
            .setPackage(AlphaIpcContract.CORE_PACKAGE)
        val bindFlags = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            Context.BIND_AUTO_CREATE or Context.BIND_INCLUDE_CAPABILITIES
        } else {
            Context.BIND_AUTO_CREATE
        }
        val bound = runCatching {
            appContext.bindService(intent, agentLifecycleConnection, bindFlags)
        }.getOrDefault(false)
        agentLifecycleBound = bound
        if (!bound) {
            synchronized(bindLock) {
                if (!agentConnectSignal.isCompleted) {
                    agentConnectSignal.complete(null)
                }
            }
        }
        return bound
    }

    private suspend fun awaitAgentLifecycleBroker(timeoutMs: Long): IAlphaAgentBroker? {
        agentLifecycleBroker?.let { return it }
        if (!ensureAgentLifecycleBound()) return null
        val signal = synchronized(bindLock) { agentConnectSignal }
        return withTimeoutOrNull(timeoutMs) { signal.await() } ?: agentLifecycleBroker
    }

    private fun resetAgentConnectSignal() {
        synchronized(bindLock) {
            if (agentConnectSignal.isCompleted) {
                agentConnectSignal = CompletableDeferred()
            }
        }
    }

    private fun unbindAgentLifecycleBroker() {
        agentLifecycleBroker = null
        if (agentLifecycleBound) {
            runCatching { appContext.unbindService(agentLifecycleConnection) }
            agentLifecycleBound = false
        }
    }

    private fun ensurePlatformBound(): Boolean {
        if (closed) return false
        if (platformBroker != null) return true
        if (platformBound) return true
        val intent = Intent(AlphaIpcContract.ACTION_PLATFORM_BROKER)
            .setPackage(AlphaIpcContract.CORE_PACKAGE)
        val bound = runCatching {
            appContext.bindService(intent, platformConnection, Context.BIND_AUTO_CREATE)
        }.getOrDefault(false)
        platformBound = bound
        if (!bound) {
            synchronized(bindLock) {
                if (!connectSignal.isCompleted) {
                    connectSignal.complete(null)
                }
            }
        }
        return bound
    }

    private suspend fun awaitPlatformBroker(timeoutMs: Long): IAlphaPlatformBroker? {
        platformBroker?.let { return it }
        if (!ensurePlatformBound()) return null
        val signal = synchronized(bindLock) { connectSignal }
        return withTimeoutOrNull(timeoutMs) { signal.await() } ?: platformBroker
    }

    private fun resetConnectSignal() {
        synchronized(bindLock) {
            if (connectSignal.isCompleted) {
                connectSignal = CompletableDeferred()
            }
        }
    }

    private fun unbindPlatformBroker() {
        val current = platformBroker
        if (current != null) {
            runCatching { current.unregisterSignInObserver(platformEventCallback) }
        }
        platformBroker = null
        if (platformBound) {
            runCatching { appContext.unbindService(platformConnection) }
            platformBound = false
        }
    }

    internal data class CloudBinding(val key: String? = null, val session: String? = null)

    companion object {
        private val planSwitchRoute = Regex("/api/v1/subscriptions/((upgrade|downgrade)/(review|confirm)|upgrade/cmd_[0-9a-f]{32}/payment)")

        internal fun cloudBinding(method: String, path: String, owner: String?): CloudBinding? {
            val session = when (path) {
                AccountBillingController.PATH_SUBSCRIPTION_PORTAL,
                AccountBillingController.PATH_SUBSCRIPTION_CANCEL,
                AccountBillingController.PATH_SUBSCRIPTION_CANCEL_UNDO -> method == "POST"
                AccountBillingController.PATH_SUBSCRIPTION_CANCEL_UNDO_REVIEW -> method == "GET"
                else -> {
                    if (!planSwitchRoute.matches(path)) return CloudBinding(key = owner)
                    method == "POST"
                }
            }
            return if (session && !owner.isNullOrBlank()) CloudBinding(session = owner) else null
        }

        internal fun encodeOptionalCloudBody(bodyJson: String?): ByteArray? =
            bodyJson?.takeIf { it.isNotEmpty() }?.toByteArray(StandardCharsets.UTF_8)

        fun parseCorePluginEnvelope(raw: String?): CorePluginReply {
            val obj = SettingsJson.parseObject(raw)
                ?: return CorePluginReply(
                    ok = false,
                    errorCode = "INVALID_REPLY",
                    errorMessage = "Malformed Core plugin response.",
                )
            val ok = obj.bool("ok") == true
            if (ok) {
                return CorePluginReply(
                    ok = true,
                    result = obj.obj("result") ?: SettingsJsonValue.Obj(emptyMap()),
                )
            }
            return CorePluginReply(
                ok = false,
                errorCode = obj.str("error") ?: "ERROR",
                errorMessage = obj.str("message") ?: "Core plugin operation failed.",
            )
        }
    }
}
