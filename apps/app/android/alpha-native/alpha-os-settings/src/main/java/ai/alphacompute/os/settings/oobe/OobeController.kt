package ai.alphacompute.os.settings.oobe

import ai.alphacompute.nativeui.theme.AlphaThemeMode
import ai.alphacompute.os.settings.bridge.SettingsJson
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class OobeStep(val index: Int, val title: String) {
    WELCOME(0, "Welcome"),
    SIGN_IN(1, "Sign In"),
    POWER_AI(2, "Power Your AI"),
    CONNECT_ESSENTIALS(3, "Connect Essentials"),
    ALL_SET(4, "All Set"),
    ;

    fun next(): OobeStep = entries.getOrElse(index + 1) { ALL_SET }

    fun previous(): OobeStep = entries.getOrElse(index - 1) { WELCOME }
}

enum class OobeAiOption(val id: String, val label: String) {
    ALPHA_CLOUD("cloud", "Alpha Cloud"),
    BYOK("own-key", "Bring Your Own Keys"),
    LOCAL_AI("local", "On-Device Local AI"),
    ;

    companion object {
        fun fromId(raw: String?): OobeAiOption? =
            entries.firstOrNull { it.id.equals(raw?.trim(), ignoreCase = true) }
    }
}

data class OobeWifiSnapshot(
    val statusLabel: String,
    val wifiConnected: Boolean,
    val networkConnected: Boolean,
    val wifiLimited: Boolean = false,
)

data class OobeDeviceBasics(
    val languageLabel: String = "System default",
    val timeZoneLabel: String = "System time",
    val wifiStatusLabel: String = "Not connected",
    val wifiConnected: Boolean = false,
    val networkConnected: Boolean = false,
    val wifiLimited: Boolean = false,
)

data class OobeCorePermissionFacts(
    val recordAudioGranted: Boolean? = null,
    val overlayGranted: Boolean? = null,
)

object OobeDeviceBasicsFormatter {
    private const val UNKNOWN_SSID_TOKEN = "<unknown ssid>"

    fun formatLanguageLabel(displayName: String?): String {
        val trimmed = displayName?.trim().orEmpty()
        if (trimmed.isEmpty()) return "System default"
        val first = trimmed.first()
        return if (first.isLowerCase()) {
            first.titlecase() + trimmed.substring(1)
        } else {
            trimmed
        }
    }

    fun formatTimeZoneLabel(timeZoneId: String?): String {
        val trimmed = timeZoneId?.trim().orEmpty()
        return if (trimmed.isEmpty()) "System time" else trimmed
    }

    fun sanitizeWifiSsid(rawSsid: String?): String? {
        val trimmed = rawSsid?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val unquoted = if (trimmed.length >= 2 && trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
            trimmed.substring(1, trimmed.length - 1).trim()
        } else {
            trimmed
        }
        if (unquoted.isEmpty()) return null
        if (unquoted.equals(UNKNOWN_SSID_TOKEN, ignoreCase = true)) return null
        if (unquoted.equals("0x", ignoreCase = true)) return null
        return unquoted
    }

    fun formatWifiStatus(
        wifiConnected: Boolean,
        hasInternet: Boolean,
        wifiSsid: String?,
        cellularConnected: Boolean,
        ethernetConnected: Boolean,
    ): OobeWifiSnapshot {
        val cleanSsid = sanitizeWifiSsid(wifiSsid)
        if (wifiConnected) {
            val limited = !hasInternet
            val label = when {
                limited && cleanSsid != null -> "$cleanSsid (limited)"
                limited -> "Wi-Fi connected (limited)"
                cleanSsid != null -> "Connected ($cleanSsid)"
                else -> "Connected via Wi-Fi"
            }
            return OobeWifiSnapshot(
                statusLabel = label,
                wifiConnected = true,
                networkConnected = hasInternet,
                wifiLimited = limited,
            )
        }
        if (ethernetConnected && hasInternet) {
            return OobeWifiSnapshot(
                statusLabel = "Connected via Ethernet",
                wifiConnected = false,
                networkConnected = true,
            )
        }
        if (cellularConnected && hasInternet) {
            return OobeWifiSnapshot(
                statusLabel = "Connected via cellular",
                wifiConnected = false,
                networkConnected = true,
            )
        }
        return OobeWifiSnapshot(
            statusLabel = "Not connected",
            wifiConnected = false,
            networkConnected = false,
        )
    }
}

data class OobeUiState(
    val step: OobeStep = OobeStep.WELCOME,
    val selectedAiOption: OobeAiOption = OobeAiOption.ALPHA_CLOUD,
    val skippedSignIn: Boolean = false,
    val oobeCompleted: Boolean = false,
    val hasMicPermission: Boolean = false,
    val hasOverlayPermission: Boolean = false,
    val selectedTheme: AlphaThemeMode = AlphaThemeMode.InkDark,
    val deviceBasics: OobeDeviceBasics = OobeDeviceBasics(),
    val statusMessage: String? = null,
    val errorMessage: String? = null,
) {
    val totalSteps: Int
        get() = OobeStep.entries.size

    val stepNumber: Int
        get() = step.index + 1
}

class OobeController(
    private val preferences: OobePreferences,
    private val systemAdapter: OobeSystemAdapter,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val _state = MutableStateFlow(OobeUiState())
    val state: StateFlow<OobeUiState> = _state.asStateFlow()

    private fun persistActiveStep() {
        preferences.setActiveStepName(_state.value.step.name)
    }

    fun start(initialTheme: AlphaThemeMode = AlphaThemeMode.InkDark) {
        val preferred = OobeAiOption.fromId(preferences.preferredEngineId()) ?: OobeAiOption.ALPHA_CLOUD
        val savedStep = OobeStep.entries.firstOrNull { it.name == preferences.activeStepName() }
        _state.update { current ->
            current.copy(
                step = savedStep ?: current.step,
                selectedAiOption = preferred,
                oobeCompleted = preferences.isOobeCompleted(),
                hasMicPermission = systemAdapter.hasRecordAudioPermission(),
                hasOverlayPermission = systemAdapter.canDrawOverlays(),
                selectedTheme = initialTheme,
                deviceBasics = systemAdapter.readDeviceBasics(),
            )
        }
    }

    fun resetToWelcomePreview() {
        _state.update { current ->
            current.copy(
                step = OobeStep.WELCOME,
                statusMessage = null,
                errorMessage = null,
                hasMicPermission = systemAdapter.hasRecordAudioPermission(),
                hasOverlayPermission = systemAdapter.canDrawOverlays(),
                deviceBasics = systemAdapter.readDeviceBasics(),
            )
        }
        persistActiveStep()
    }

    fun beginSetup() {
        _state.update {
            it.copy(
                step = OobeStep.SIGN_IN,
                statusMessage = null,
                errorMessage = null,
            )
        }
        persistActiveStep()
    }

    fun nextStep() {
        _state.update { current ->
            current.copy(
                step = current.step.next(),
                statusMessage = null,
                errorMessage = null,
            )
        }
        persistActiveStep()
    }

    fun previousStep() {
        _state.update { current ->
            current.copy(
                step = current.step.previous(),
                statusMessage = null,
                errorMessage = null,
            )
        }
        persistActiveStep()
    }

    fun goToStep(step: OobeStep) {
        _state.update { current ->
            current.copy(
                step = step,
                statusMessage = null,
                errorMessage = null,
            )
        }
        persistActiveStep()
    }

    fun skipSignIn() {
        _state.update { current ->
            val nextOption = if (current.selectedAiOption == OobeAiOption.ALPHA_CLOUD) {
                OobeAiOption.BYOK
            } else {
                current.selectedAiOption
            }
            current.copy(
                skippedSignIn = true,
                selectedAiOption = nextOption,
                step = OobeStep.POWER_AI,
                statusMessage = null,
                errorMessage = null,
            )
        }
        persistActiveStep()
    }

    fun syncAccountSignedIn(isSignedIn: Boolean) {
        if (!isSignedIn) return
        preferences.setDeviceConfiguredFlag(true)
        _state.update { current ->
            current.copy(
                skippedSignIn = false,
                selectedAiOption = if (current.step == OobeStep.SIGN_IN) {
                    OobeAiOption.ALPHA_CLOUD
                } else {
                    current.selectedAiOption
                },
            )
        }
    }

    fun syncDeviceConfigured(configured: Boolean) {
        if (configured) {
            preferences.setDeviceConfiguredFlag(true)
        }
    }

    fun selectAiOption(option: OobeAiOption) {
        _state.update {
            it.copy(
                selectedAiOption = option,
                statusMessage = null,
                errorMessage = null,
            )
        }
    }

    fun selectTheme(mode: AlphaThemeMode) {
        _state.update { it.copy(selectedTheme = mode) }
    }

    fun refreshPermissions() {
        _state.update { current ->
            current.copy(
                hasMicPermission = systemAdapter.hasRecordAudioPermission(),
                hasOverlayPermission = systemAdapter.canDrawOverlays(),
                deviceBasics = systemAdapter.readDeviceBasics(),
            )
        }
    }

    fun applyCorePermissionFacts(facts: OobeCorePermissionFacts) {
        _state.update { current ->
            current.copy(
                hasMicPermission = facts.recordAudioGranted ?: systemAdapter.hasRecordAudioPermission(),
                hasOverlayPermission = systemAdapter.canDrawOverlays() || (facts.overlayGranted == true),
            )
        }
    }

    fun openMicPermissionSettings(): Boolean = systemAdapter.openMicPermissionSettings()

    fun refreshDeviceBasics() {
        _state.update { current ->
            current.copy(deviceBasics = systemAdapter.readDeviceBasics())
        }
    }

    fun openLanguageSettings(): Boolean {
        val opened = systemAdapter.openLanguageSettings()
        _state.update {
            it.copy(
                errorMessage = if (opened) null else "Could not open Android language settings.",
            )
        }
        return opened
    }

    fun openDateTimeSettings(): Boolean {
        val opened = systemAdapter.openDateTimeSettings()
        _state.update {
            it.copy(
                errorMessage = if (opened) null else "Could not open Android date and time settings.",
            )
        }
        return opened
    }

    fun openWifiSettings(): Boolean {
        val opened = systemAdapter.openWifiSettings()
        _state.update {
            it.copy(
                errorMessage = if (opened) null else "Could not open Android Wi-Fi settings.",
            )
        }
        return opened
    }

    fun openOverlayPermissionSettings(): Boolean {
        val opened = systemAdapter.openOverlayPermissionSettings()
        if (!opened) {
            _state.update {
                it.copy(errorMessage = "Could not open Android overlay permission settings.")
            }
        }
        return opened
    }

    fun completeOnboarding(): Boolean {
        val selectedEngine = _state.value.selectedAiOption.id
        preferences.setOobeCompleted(
            completed = true,
            completedAtMs = clockMs(),
            preferredEngineId = selectedEngine,
        )
        preferences.setDeviceConfiguredFlag(true)
        systemAdapter.disableFirstBootReceiver()
        val launchedHome = systemAdapter.launchHome()
        _state.update { current ->
            current.copy(
                oobeCompleted = true,
                statusMessage = if (launchedHome) "Alpha setup complete." else null,
                errorMessage = if (launchedHome) null else "Setup saved, but Home could not be launched.",
            )
        }
        return launchedHome
    }

    companion object {
        fun parseCorePermissionFacts(rawJson: String?): OobeCorePermissionFacts {
            val obj = SettingsJson.parseObject(rawJson) ?: return OobeCorePermissionFacts()
            return OobeCorePermissionFacts(
                recordAudioGranted = obj.bool("recordAudioPermissionGranted"),
                overlayGranted = obj.bool("overlayPermissionGranted"),
            )
        }
    }
}
