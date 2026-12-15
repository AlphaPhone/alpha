package ai.alphacompute.os.settings.bridge

import ai.alphacompute.ipc.AlphaIpcContract
import ai.alphacompute.ipc.IAlphaAgentBroker
import ai.alphacompute.ipc.IAlphaCarrierVisit
import ai.alphacompute.ipc.IAlphaCloudCallback
import ai.alphacompute.ipc.IAlphaEventCallback
import ai.alphacompute.ipc.IAlphaPlatformBroker
import ai.alphacompute.ipc.PfdStreams
import ai.alphacompute.nativeapp.common.ipc.AlphaBinderContract
import ai.alphacompute.nativeapp.common.ipc.AndroidBinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.BinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.BrokerRequestFrame
import ai.alphacompute.nativeapp.common.ipc.MailRevocation
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.nativeapp.common.ipc.forSession
import ai.alphacompute.os.settings.account.AccountBillingController
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.ParcelFileDescriptor
import androidx.core.net.toUri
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
    val agentStartReview: StateFlow<String?>? get() = null

    fun start()
    fun close()

    suspend fun agentRequest(
        session: ResidentSession,
        method: String,
        path: String,
        bodyJson: String? = null,
        timeoutMs: Long = 8_000L,
    ): SettingsBrokerReply

    suspend fun agentLifecycle(command: String, current: (() -> Boolean)? = null): SettingsBrokerReply =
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

    suspend fun signInCall(method: String, argsJson: String = "{}", current: (() -> Boolean)? = null): String?

    suspend fun corePluginCall(pluginName: String, method: String, argsJson: String = "{}"): CorePluginReply

    suspend fun setAgentGoogleConsent(gmailChanges: Boolean, calendarEdits: Boolean): Boolean

    suspend fun setAgentGoogleConsentForAccount(
        expectedCredentialId: String, gmailChanges: Boolean, calendarEdits: Boolean, driveChanges: Boolean,
    ): Boolean = false

    suspend fun reconcileMail(owner: String, readable: Set<String>, current: suspend () -> Boolean) {}
    suspend fun calendarPause(owner: String): String? = null
    suspend fun keepCalendarPause(owner: String, receipt: String?): Boolean = false

    suspend fun diagnosticsFactsJson(): String?

    fun openExternalUrl(url: String): Boolean

    fun observePlatformEvents(listener: (eventName: String, payloadJson: String) -> Unit): () -> Unit
}

internal class SettingsCoreBinding<T : Any>(
    private val trusted: () -> Boolean,
    private val bind: (SettingsCoreBinding<T>.Connection) -> Boolean,
    private val unbind: (ServiceConnection) -> Unit,
    private val resolve: (IBinder) -> T?,
    private val observe: (T) -> Unit = {},
    private val retire: (T) -> Unit = {},
) {
    private var active: Connection? = null
    private var closed = false

    val connected: Boolean get() = synchronized(this) { active?.broker != null }

    private fun trustedCore() = runCatching(trusted).getOrDefault(false)

    fun start() {
        request()
    }

    @Synchronized
    private fun request(): CompletableDeferred<T?>? {
        if (closed) return null
        active?.let { return it.signal }
        if (!trustedCore()) return null
        val link = Connection()
        active = link
        if (!runCatching { bind(link) }.getOrDefault(false)) {
            release(link)
            return null
        }
        return link.signal
    }

    suspend fun await(timeoutMs: Long): T? {
        val signal = request() ?: return null
        val broker = withTimeoutOrNull(timeoutMs) { signal.await() } ?: return null
        return synchronized(this) { broker.takeIf { !closed && active?.signal === signal } }
    }

    fun disconnect() = release(synchronized(this) { active })

    fun close() {
        synchronized(this) { closed = true }
        disconnect()
    }

    private fun release(link: Connection?) {
        if (link == null) return
        val broker = synchronized(this) {
            if (active !== link) return
            active = null
            link.signal.complete(null)
            link.broker
        }
        if (broker != null) runCatching { retire(broker) }
        runCatching { unbind(link) }
    }

    inner class Connection : ServiceConnection {
        var signal = CompletableDeferred<T?>()
            private set
        var broker: T? = null
            private set

        override fun onServiceConnected(name: ComponentName?, service: IBinder?) =
            deliver(name?.packageName) { service?.let(resolve) }

        fun deliver(packageName: String?, read: () -> T?) {
            val proxy = synchronized(this@SettingsCoreBinding) {
                if (closed || active !== this || broker != null) return
                if (packageName == AlphaIpcContract.CORE_PACKAGE && trustedCore()) runCatching(read).getOrNull() else null
            } ?: return release(this)
            runCatching { observe(proxy) }
            synchronized(this@SettingsCoreBinding) {
                if (!closed && active === this) {
                    broker = proxy
                    signal.complete(proxy)
                    return
                }
            }
            runCatching { retire(proxy) }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            synchronized(this@SettingsCoreBinding) {
                if (active !== this) return
                broker = null
                if (signal.isCompleted) signal = CompletableDeferred()
            }
        }

        override fun onBindingDied(name: ComponentName?) = release(this)
        override fun onNullBinding(name: ComponentName?) = release(this)
    }
}

class AndroidSettingsPlatformBridge(
    context: Context,
    private val agentProbe: BinderBrokerProbe = AndroidBinderBrokerProbe(context.applicationContext),
) : SettingsPlatformBridge {
    private val appContext = context.applicationContext
    private val eventListeners = CopyOnWriteArraySet<(String, String) -> Unit>()

    @Volatile
    private var agentStarted: Boolean = false

    @Volatile
    private var closed: Boolean = false

    override val isPlatformConnected: Boolean
        get() = platform.connected

    override val residentSession get() = agentProbe.ownerSession
    override val agentStartReview get() = agentProbe.agentStartReview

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

    private fun <T : Any> coreBinding(
        action: String,
        flags: Int,
        resolve: (IBinder) -> T?,
        observe: (T) -> Unit = {},
        retire: (T) -> Unit = {},
    ) = SettingsCoreBinding(
        trusted = { AlphaIpcContract.hasSameSignatureAsCore(appContext) },
        bind = { connection ->
            val intent = Intent(action).setPackage(AlphaIpcContract.CORE_PACKAGE)
            appContext.bindService(intent, connection, flags)
        },
        unbind = { appContext.unbindService(it) },
        resolve = resolve,
        observe = observe,
        retire = retire,
    )

    private val platform = coreBinding(
        action = AlphaIpcContract.ACTION_PLATFORM_BROKER,
        flags = Context.BIND_AUTO_CREATE,
        resolve = IAlphaPlatformBroker.Stub::asInterface,
        observe = { it.registerSignInObserver(platformEventCallback) },
        retire = { it.unregisterSignInObserver(platformEventCallback) },
    )
    private val lifecycle = coreBinding(
        action = AlphaIpcContract.ACTION_AGENT_BROKER,
        flags = AlphaBinderContract.agentBrokerBindFlags(),
        resolve = IAlphaAgentBroker.Stub::asInterface,
    )

    override fun start() {
        if (closed) return
        ensureAgentBound()
        lifecycle.start()
        platform.start()
    }

    override fun close() {
        closed = true
        eventListeners.clear()
        platform.close()
        lifecycle.close()
        if (agentStarted) {
            runCatching { agentProbe.unbind() }
            agentStarted = false
        }
    }

    override fun reconnectAgent() {
        if (closed) return
        lifecycle.disconnect()
        if (agentStarted) {
            runCatching { agentProbe.unbind() }
            agentStarted = false
        }
        ensureAgentBound()
        lifecycle.start()
    }

    override suspend fun agentLifecycle(command: String, current: (() -> Boolean)?): SettingsBrokerReply = withContext(Dispatchers.IO) {
        val broker = lifecycle.await(2_000L)
            ?: return@withContext SettingsBrokerReply(
                status = 0,
                errorCode = "disconnected",
                errorMessage = "Alpha service is not connected.",
            )
        if (current != null && !withContext(Dispatchers.Main.immediate) { current() }) {
            return@withContext SettingsBrokerReply(errorCode = "stale")
        }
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
        val broker = lifecycle.await(1_500L) ?: return@withContext null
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
        val broker = platform.await(2_000L)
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

    override suspend fun signInCall(method: String, argsJson: String, current: (() -> Boolean)?): String? = withContext(Dispatchers.IO) {
        val broker = platform.await(if (method == "startGoogle") 4_000L else 2_000L) ?: return@withContext null
        if (current != null && !withContext(Dispatchers.Main.immediate) { current() }) return@withContext null
        runCatching { broker.signInCall(method, argsJson) }.getOrNull()
    }

    // spec/app/settings/carrier.md, "Opening the page reads nothing; leaving it, the phone locking or Alpha going to the background forgets everything it read, and an answer that comes later is refused"
    internal suspend fun carrierSetup(eidOnly: Boolean, visitCurrent: () -> Boolean): SettingsJsonValue.Obj? =
        withContext(Dispatchers.IO) {
            val visit = object : IAlphaCarrierVisit.Stub() {
                override fun current(): Boolean =
                    !closed && visitCurrent() && AlphaIpcContract.isInteractiveAndUnlocked(appContext)
            }
            val broker = platform.await(2_000L) ?: return@withContext null
            if (!visit.current()) return@withContext null
            val raw = runCatching { broker.readCarrierSetup(eidOnly, visit) }.getOrNull()
            if (!visit.current()) return@withContext null
            parseCorePluginEnvelope(raw).takeIf { it.ok }?.result
        }

    override suspend fun corePluginCall(
        pluginName: String,
        method: String,
        argsJson: String,
    ): CorePluginReply = withContext(Dispatchers.IO) {
        val broker = platform.await(2_000L)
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
            val broker = platform.await(2_000L) ?: return@withContext false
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
        val broker = platform.await(2_000L) ?: return@withContext false
        runCatching {
            broker.setAgentGoogleConsentForAccount(expectedCredentialId, gmailChanges, calendarEdits, driveChanges)
        }.getOrDefault(false)
    }

    // spec/app/account/google.md, "A readback replaces the accounts, says when one allows less than before, and forgets the mail of every account no longer listed or no longer readable"
    private val mailGrants by lazy { appContext.getSharedPreferences("google_mail_links", Context.MODE_PRIVATE) }

    override suspend fun reconcileMail(owner: String, readable: Set<String>, current: suspend () -> Boolean) {
        val prior = withContext(Dispatchers.IO) {
            runCatching { mailGrants.getStringSet(owner, null).orEmpty().toSet() }.getOrNull()
        } ?: return
        if (prior == readable || !current()) return
        withContext(Dispatchers.IO) {
            runCatching {
                val retired = prior - readable
                if (retired.isNotEmpty()) {
                    val pm = appContext.packageManager
                    val provider = pm.resolveContentProvider(MailRevocation.AUTHORITY, 0)
                    if (provider?.packageName != MailRevocation.INBOX ||
                        pm.checkSignatures(appContext.packageName, MailRevocation.INBOX) != PackageManager.SIGNATURE_MATCH
                    ) return@runCatching
                    for (batch in retired.chunked(MailRevocation.LIMIT)) {
                        val input = batch.joinToString(":", prefix = "$owner:")
                        val result = appContext.contentResolver.call(MailRevocation.AUTHORITY, MailRevocation.METHOD, input, null)
                        if (result?.getBoolean(MailRevocation.RECEIPT) != true) return@runCatching
                    }
                }
                mailGrants.edit().putStringSet(owner, readable).commit()
            }
        }
    }

    private val calendarPauses by lazy { appContext.getSharedPreferences("calendar_disconnects", Context.MODE_PRIVATE) }

    override suspend fun calendarPause(owner: String): String? = withContext(Dispatchers.IO) {
        runCatching { calendarPauses.getString(owner, null) }.getOrNull()
    }

    override suspend fun keepCalendarPause(owner: String, receipt: String?): Boolean = withContext(Dispatchers.IO) {
        calendarPauses.edit().putString(owner, receipt)
            .putString("receipt_checkpoint", UUID.randomUUID().toString()).commit()
    }

    override suspend fun diagnosticsFactsJson(): String? = withContext(Dispatchers.IO) {
        val broker = platform.await(2_000L) ?: return@withContext null
        runCatching { broker.diagnosticsFactsJson() }.getOrNull()
    }

    override fun openExternalUrl(url: String): Boolean {
        val parsed = runCatching { url.toUri() }.getOrNull() ?: return false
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
