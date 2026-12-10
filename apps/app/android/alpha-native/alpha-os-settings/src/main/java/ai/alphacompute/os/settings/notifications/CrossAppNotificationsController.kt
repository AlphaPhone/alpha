package ai.alphacompute.os.settings.notifications

import ai.alphacompute.os.settings.bridge.SettingsJson
import ai.alphacompute.os.settings.bridge.SettingsJsonValue
import ai.alphacompute.os.settings.bridge.SettingsPlatformBridge
import android.content.Context
import android.content.Intent
import android.provider.Settings
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class CrossAppNotificationsUiState(
    val loading: Boolean = false,
    val available: Boolean = false,
    val revision: String = "",
    val enabled: Boolean = false,
    val paused: Boolean = false,
    val accessGranted: Boolean = false,
    val connected: Boolean = false,
    val historyEnabled: Boolean = false,
    val historyUnavailable: Boolean = false,
    val selectedAppsCount: Int = 0,
    val statusMessage: String? = null,
)

interface CrossAppNotificationsAdapter {
    suspend fun readStatus(): CrossAppStatusReply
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

internal fun parseCrossAppStatusObj(obj: SettingsJsonValue.Obj?): CrossAppNotificationsUiState? {
    if (obj == null) return null
    val revision = obj.str("revision")?.trim().orEmpty()
    val appCount = obj.arr("apps")?.items?.size ?: 0
    return CrossAppNotificationsUiState(
        loading = false,
        available = true,
        revision = revision,
        enabled = obj.bool("enabled") == true,
        paused = obj.bool("paused") == true,
        accessGranted = obj.bool("accessGranted") == true,
        connected = obj.bool("connected") == true,
        historyEnabled = obj.bool("history") == true,
        historyUnavailable = obj.bool("historyUnavailable") == true,
        selectedAppsCount = appCount,
        statusMessage = null,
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

    override suspend fun setCollectionEnabled(expectedRevision: String, enabled: Boolean): CrossAppStatusReply {
        val args = SettingsJson.obj(
            "expectedRevision" to SettingsJson.quote(expectedRevision),
            "enabled" to enabled.toString(),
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

    fun refresh() {
        _state.value = _state.value.copy(loading = true)
        scope.launch {
            applyReply(adapter.readStatus(), fallbackUnavailable = "Notification collection requires an active Alpha sign-in.")
        }
    }

    fun setCollectionEnabled(enabled: Boolean) {
        val current = _state.value
        if (!current.available) {
            refresh()
            return
        }
        _state.value = current.copy(loading = true, statusMessage = null)
        scope.launch {
            applyReply(
                adapter.setCollectionEnabled(current.revision, enabled),
                fallbackUnavailable = "Could not update cross-app notification collection.",
            )
        }
    }

    fun setHistoryEnabled(enabled: Boolean) {
        val current = _state.value
        if (!current.available || (!current.enabled && enabled)) {
            return
        }
        _state.value = current.copy(loading = true, statusMessage = null)
        scope.launch {
            applyReply(
                adapter.setHistoryEnabled(current.revision, enabled),
                fallbackUnavailable = "Could not update notification history setting.",
            )
        }
    }

    fun resumeCollection() {
        val current = _state.value
        if (!current.available) return
        _state.value = current.copy(loading = true, statusMessage = null)
        scope.launch {
            applyReply(
                adapter.resumeCollection(current.revision),
                fallbackUnavailable = "Could not resume notification collection.",
            )
        }
    }

    fun clearHistory() {
        val current = _state.value
        if (!current.available) return
        _state.value = current.copy(loading = true, statusMessage = null)
        scope.launch {
            val reply = adapter.clearHistory(current.revision)
            val parsed = parseReply(reply)
            if (parsed != null) {
                _state.value = parsed.copy(statusMessage = "Cleared saved notification history.")
            } else {
                applyReply(reply, fallbackUnavailable = "Could not clear notification history.")
            }
        }
    }

    fun openNotificationAccessSettings(): Boolean {
        val opened = adapter.openNotificationAccessSettings()
        if (!opened) {
            _state.value = _state.value.copy(
                statusMessage = "Open Android Settings > Notifications > Notification access to allow Alpha.",
            )
        }
        return opened
    }

    fun close() {
        scope.cancel()
    }

    private fun parseReply(reply: CrossAppStatusReply): CrossAppNotificationsUiState? {
        if (!reply.ok) return null
        return parseCrossAppStatusObj(reply.result) ?: parseCrossAppStatusJson(reply.statusJson)
    }

    private fun applyReply(reply: CrossAppStatusReply, fallbackUnavailable: String) {
        val parsed = parseReply(reply)
        if (parsed != null) {
            _state.value = parsed
            return
        }
        val current = _state.value
        val detail = reply.errorMessage?.trim()?.takeIf { it.isNotEmpty() } ?: fallbackUnavailable
        _state.value = current.copy(
            loading = false,
            available = current.available && reply.ok,
            statusMessage = detail,
        )
    }
}
