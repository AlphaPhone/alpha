package ai.alphacompute.os.settings.oobe

import ai.alphacompute.nativeui.theme.AlphaThemeMode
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

data class OobeUiState(
    val step: OobeStep = OobeStep.WELCOME,
    val selectedAiOption: OobeAiOption = OobeAiOption.ALPHA_CLOUD,
    val skippedSignIn: Boolean = false,
    val oobeCompleted: Boolean = false,
    val hasMicPermission: Boolean = false,
    val hasOverlayPermission: Boolean = false,
    val selectedTheme: AlphaThemeMode = AlphaThemeMode.InkDark,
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

    fun start(initialTheme: AlphaThemeMode = AlphaThemeMode.InkDark) {
        val preferred = OobeAiOption.fromId(preferences.preferredEngineId()) ?: OobeAiOption.ALPHA_CLOUD
        _state.update { current ->
            current.copy(
                selectedAiOption = preferred,
                oobeCompleted = preferences.isOobeCompleted(),
                hasMicPermission = systemAdapter.hasRecordAudioPermission(),
                hasOverlayPermission = systemAdapter.canDrawOverlays(),
                selectedTheme = initialTheme,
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
            )
        }
    }

    fun beginSetup() {
        _state.update {
            it.copy(
                step = OobeStep.SIGN_IN,
                statusMessage = null,
                errorMessage = null,
            )
        }
    }

    fun nextStep() {
        _state.update { current ->
            current.copy(
                step = current.step.next(),
                statusMessage = null,
                errorMessage = null,
            )
        }
    }

    fun previousStep() {
        _state.update { current ->
            current.copy(
                step = current.step.previous(),
                statusMessage = null,
                errorMessage = null,
            )
        }
    }

    fun goToStep(step: OobeStep) {
        _state.update { current ->
            current.copy(
                step = step,
                statusMessage = null,
                errorMessage = null,
            )
        }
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
            )
        }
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
}
