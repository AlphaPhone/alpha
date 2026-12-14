package ai.alphacompute.os.settings.notifications

import ai.alphacompute.os.settings.bridge.SettingsJson
import ai.alphacompute.os.settings.bridge.SettingsJsonValue
import ai.alphacompute.os.settings.bridge.SettingsPlatformBridge
import android.content.Context
import android.content.Intent
import android.provider.Settings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class NotificationApp(val packageName: String, val label: String, val available: Boolean, val preview: Boolean)
data class HistoryEvent(val appLabel: String, val at: Long, val event: String)

sealed interface NotificationChange {
    data class Collection(val enabled: Boolean) : NotificationChange
    data class History(val enabled: Boolean) : NotificationChange
    data object Resume : NotificationChange
    data object Clear : NotificationChange
    data class Add(val app: NotificationApp) : NotificationChange
    data class Remove(val app: NotificationApp) : NotificationChange
    data class Preview(val app: NotificationApp) : NotificationChange
}

data class CrossAppNotificationsUiState(
    val ticket: Long = 0,
    val review: NotificationChange? = null,
    val apps: List<NotificationApp> = emptyList(),
    val choices: List<NotificationApp>? = null,
    val history: List<HistoryEvent>? = null,
    val loading: Boolean = false,
    val revision: String = "",
    val enabled: Boolean = false,
    val paused: Boolean = false,
    val accessGranted: Boolean = false,
    val connected: Boolean = false,
    val historyEnabled: Boolean = false,
    val historyUnavailable: Boolean = false,
    val statusMessage: String? = null,
) {
    val available get() = revision.isNotBlank()
    val ready get() = available && !loading && review == null
    val selectedAppsCount get() = apps.size
    val collectionSummary: String
        get() = when {
            loading -> "Checking notification settings…"
            !available -> "Notification settings unavailable"
            !enabled -> "Let Alpha read notifications from chosen apps"
            paused -> "Paused until resumed"
            !accessGranted -> "Allow notification access in Android Settings"
            !connected -> "Waiting for Android to connect"
            selectedAppsCount == 0 -> "Collection enabled on this device"
            selectedAppsCount == 1 -> "Collecting from 1 selected app"
            else -> "Collecting from $selectedAppsCount selected apps"
        }
}

interface CrossAppNotificationsAdapter {
    suspend fun readStatus(): CrossAppStatusReply
    suspend fun readChoices(): CrossAppStatusReply
    suspend fun readHistory(): CrossAppStatusReply
    suspend fun setApps(expectedRevision: String, apps: List<NotificationApp>): CrossAppStatusReply
    suspend fun setCollectionEnabled(expectedRevision: String, enabled: Boolean): CrossAppStatusReply
    suspend fun setHistoryEnabled(expectedRevision: String, enabled: Boolean): CrossAppStatusReply
    suspend fun resumeCollection(expectedRevision: String): CrossAppStatusReply
    suspend fun clearHistory(expectedRevision: String): CrossAppStatusReply
    fun openNotificationAccessSettings(): Boolean
}

data class CrossAppStatusReply(
    val ok: Boolean,
    val result: SettingsJsonValue.Obj? = null,
    val statusJson: String? = null,
    val errorCode: String? = null,
    val errorMessage: String? = null,
)

private fun parseApps(obj: SettingsJsonValue.Obj, selected: Boolean): List<NotificationApp>? {
    val packages = mutableSetOf<String>()
    return obj.arr("apps")?.items?.map { item ->
        val app = item as? SettingsJsonValue.Obj ?: return null
        val name = app.str("packageName")?.takeIf { it.isNotBlank() && packages.add(it) } ?: return null
        NotificationApp(
            name,
            app.str("label")?.takeIf { it.isNotBlank() } ?: name,
            if (selected) app.bool("available") ?: false else true,
            selected && app.bool("preview") == true,
        )
    }
}

private fun parseHistory(obj: SettingsJsonValue.Obj): List<HistoryEvent>? =
    obj.arr("items")?.items?.take(100)?.map { item ->
        val row = item as? SettingsJsonValue.Obj ?: return null
        HistoryEvent(row.str("appLabel") ?: return null, row.long("at") ?: return null, row.str("state") ?: return null)
    }

internal fun parseCrossAppStatusObj(obj: SettingsJsonValue.Obj?): CrossAppNotificationsUiState? {
    if (obj == null) return null
    return CrossAppNotificationsUiState(
        revision = obj.str("revision")?.takeIf { it.isNotBlank() } ?: return null,
        enabled = obj.bool("enabled") ?: return null,
        paused = obj.bool("paused") ?: return null,
        accessGranted = obj.bool("accessGranted") ?: return null,
        connected = obj.bool("connected") ?: return null,
        historyEnabled = obj.bool("history") ?: return null,
        historyUnavailable = obj.bool("historyUnavailable") ?: return null,
        apps = parseApps(obj, selected = true) ?: return null,
    )
}

internal fun parseCrossAppStatusJson(raw: String?): CrossAppNotificationsUiState? =
    parseCrossAppStatusObj(SettingsJson.parseObject(raw))

class BridgeCrossAppNotificationsAdapter(
    private val context: Context,
    private val platformBridge: SettingsPlatformBridge,
) : CrossAppNotificationsAdapter {
    private val appContext = context.applicationContext

    override suspend fun readStatus(): CrossAppStatusReply =
        callNotifications("crossAppStatus", "{}")

    override suspend fun readChoices() = callNotifications("notificationApps", "{}")

    override suspend fun readHistory() = callNotifications("notificationHistory", "{}")

    override suspend fun setApps(expectedRevision: String, apps: List<NotificationApp>): CrossAppStatusReply {
        val args = SettingsJson.obj(
            "expectedRevision" to SettingsJson.quote(expectedRevision),
            "apps" to apps.joinToString(prefix = "[", postfix = "]") {
                SettingsJson.obj("packageName" to SettingsJson.quote(it.packageName), "preview" to it.preview.toString())
            },
        )
        return callNotifications("setNotificationPolicy", args)
    }

    override suspend fun setCollectionEnabled(expectedRevision: String, enabled: Boolean): CrossAppStatusReply {
        val args = SettingsJson.obj(
            "expectedRevision" to SettingsJson.quote(expectedRevision),
            "enabled" to enabled.toString(),
            "history" to if (enabled) null else "false",
        )
        return callNotifications("setNotificationPolicy", args)
    }

    override suspend fun setHistoryEnabled(expectedRevision: String, enabled: Boolean): CrossAppStatusReply {
        val args = SettingsJson.obj(
            "expectedRevision" to SettingsJson.quote(expectedRevision),
            "history" to enabled.toString(),
        )
        return callNotifications("setNotificationPolicy", args)
    }

    override suspend fun resumeCollection(expectedRevision: String): CrossAppStatusReply {
        val args = SettingsJson.obj(
            "expectedRevision" to SettingsJson.quote(expectedRevision),
        )
        return callNotifications("resumeCrossApp", args)
    }

    override suspend fun clearHistory(expectedRevision: String): CrossAppStatusReply {
        val args = SettingsJson.obj(
            "expectedRevision" to SettingsJson.quote(expectedRevision),
        )
        return callNotifications("clearNotificationHistory", args)
    }

    override fun openNotificationAccessSettings(): Boolean {
        val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching {
            if (intent.resolveActivity(appContext.packageManager) != null) {
                appContext.startActivity(intent)
                true
            } else {
                false
            }
        }.getOrDefault(false)
    }

    private suspend fun callNotifications(method: String, argsJson: String): CrossAppStatusReply {
        val reply = platformBridge.corePluginCall(PLUGIN_NOTIFICATIONS, method, argsJson)
        return CrossAppStatusReply(
            ok = reply.ok,
            result = reply.result,
            errorCode = reply.errorCode,
            errorMessage = reply.errorMessage,
        )
    }

    private companion object {
        private const val PLUGIN_NOTIFICATIONS = "ElizaNotifications"
    }
}

class CrossAppNotificationsController(
    private val adapter: CrossAppNotificationsAdapter,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val _state = MutableStateFlow(CrossAppNotificationsUiState())
    val state: StateFlow<CrossAppNotificationsUiState> = _state.asStateFlow()

    fun retire() {
        _state.update { CrossAppNotificationsUiState(ticket = it.ticket + 1) }
    }

    fun refresh() {
        retire()
        request(_state.value, adapter::readStatus, ::parseReply)
    }

    fun toggleChoices(current: CrossAppNotificationsUiState) {
        if (!current.ready) return
        if (current.choices != null) {
            _state.compareAndSet(current, current.copy(choices = null))
            return
        }
        request(current, adapter::readChoices) { reply ->
            val choices = parseApps(reply.result ?: return@request null, selected = false) ?: return@request null
            val selected = current.apps.mapTo(mutableSetOf()) { it.packageName }
            current.copy(choices = choices.filterNot { it.packageName in selected }.sortedBy { it.label })
        }
    }

    fun toggleHistory(current: CrossAppNotificationsUiState) {
        if (!current.ready || !current.historyEnabled) return
        if (current.history != null) {
            _state.compareAndSet(current, current.copy(history = null))
            return
        }
        request(current, adapter::readHistory) { reply ->
            val history = parseHistory(reply.result ?: return@request null) ?: return@request null
            current.copy(history = history)
        }
    }

    fun choose(current: CrossAppNotificationsUiState, change: NotificationChange) {
        if (!current.ready) return
        val review = when (change) {
            is NotificationChange.Collection -> {
                if (change.enabled == current.enabled) return
                change.enabled
            }
            is NotificationChange.History -> {
                if (change.enabled == current.historyEnabled || change.enabled && (!current.enabled || current.historyUnavailable)) return
                change.enabled
            }
            NotificationChange.Resume -> if (current.enabled && current.paused) true else return
            NotificationChange.Clear -> if (current.historyEnabled || current.historyUnavailable) true else return
            is NotificationChange.Add -> if (change.app in current.choices.orEmpty()) false else return
            is NotificationChange.Remove -> if (change.app in current.apps) false else return
            is NotificationChange.Preview -> {
                if (change.app !in current.apps || !change.app.preview && (!change.app.available || !current.enabled)) return
                !change.app.preview
            }
        }
        if (review) _state.compareAndSet(current, current.copy(ticket = current.ticket + 1, review = change))
        else applyChange(current, change)
    }

    fun cancel(current: CrossAppNotificationsUiState) {
        _state.compareAndSet(current, current.copy(ticket = current.ticket + 1, review = null))
    }

    fun confirm(current: CrossAppNotificationsUiState) {
        applyChange(current, current.review ?: return)
    }

    private fun applyChange(current: CrossAppNotificationsUiState, change: NotificationChange) {
        val revision = current.revision
        request(current, {
            when (change) {
                is NotificationChange.Collection -> adapter.setCollectionEnabled(revision, change.enabled)
                is NotificationChange.History -> adapter.setHistoryEnabled(revision, change.enabled)
                NotificationChange.Resume -> adapter.resumeCollection(revision)
                NotificationChange.Clear -> adapter.clearHistory(revision)
                is NotificationChange.Add -> adapter.setApps(revision, current.apps + change.app.copy(preview = false))
                is NotificationChange.Remove -> adapter.setApps(revision, current.apps - change.app)
                is NotificationChange.Preview -> adapter.setApps(revision, current.apps.map {
                    if (it == change.app) it.copy(preview = !it.preview) else it
                })
            }
        }) { reply ->
            val policy = parseReply(reply) ?: return@request null
            if (change == NotificationChange.Clear) policy.copy(statusMessage = "Cleared saved notification history.") else policy
        }
    }

    private fun request(
        current: CrossAppNotificationsUiState,
        send: suspend () -> CrossAppStatusReply,
        decode: (CrossAppStatusReply) -> CrossAppNotificationsUiState?,
    ) {
        val empty = CrossAppNotificationsUiState(ticket = current.ticket + 1)
        val pending = current.copy(ticket = empty.ticket, loading = true, review = null, statusMessage = null)
        if (!_state.compareAndSet(current, pending)) return
        fun stillPending(live: CrossAppNotificationsUiState) = live.loading && live.ticket == pending.ticket
        scope.launch {
            if (!stillPending(_state.value)) return@launch
            val next = try {
                val reply = send()
                if (reply.ok) decode(reply)?.copy(ticket = empty.ticket)
                else reply.errorMessage?.takeIf { it.isNotBlank() }?.let { empty.copy(statusMessage = it) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            _state.update { live ->
                when {
                    !stillPending(live) -> live
                    next == null -> empty.copy(statusMessage = "Could not verify notification settings. Refresh to try again.")
                    next.statusMessage == null && live.statusMessage != null -> next.copy(statusMessage = live.statusMessage)
                    else -> next
                }
            }
        }
    }

    fun openNotificationAccessSettings(): Boolean {
        val ticket = _state.value.ticket
        val opened = adapter.openNotificationAccessSettings()
        if (!opened) {
            _state.update { live ->
                if (live.ticket != ticket) live else live.copy(
                    statusMessage = "Open Android Settings > Notifications > Notification access to allow Alpha.",
                )
            }
        }
        return opened
    }

    fun close() {
        retire()
        scope.cancel()
    }

    private fun parseReply(reply: CrossAppStatusReply): CrossAppNotificationsUiState? {
        if (!reply.ok) return null
        return parseCrossAppStatusObj(reply.result) ?: parseCrossAppStatusJson(reply.statusJson)
    }
}
