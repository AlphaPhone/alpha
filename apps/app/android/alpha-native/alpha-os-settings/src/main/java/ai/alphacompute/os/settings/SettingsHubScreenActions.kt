package ai.alphacompute.os.settings

import ai.alphacompute.ipc.NativeSettingsScreen
import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.nativeapp.common.screen.ScreenSurface
import ai.alphacompute.nativeipc.AvfTerminalState
import ai.alphacompute.nativeipc.LinuxCliBridgeState
import ai.alphacompute.nativeipc.LocalAiMeteredPrompt
import ai.alphacompute.nativeipc.LocalAiState
import ai.alphacompute.nativeipc.ProfilePreviewState
import ai.alphacompute.os.settings.device.DevicePrivacyRoute
import ai.alphacompute.os.settings.updates.SystemUpdatesUiState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first

// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
internal enum class SettingsHubSection(
    val route: String,
    val label: String = NativeSettingsScreen.OWNER_PAGES.getValue("settings-os-$route"),
    val panel: NativeSettingsScreen.Panel? = null,
    val layer: String = panel?.layer ?: "settings-os-$route",
) {
    ACCOUNT(AlphaSettingsRoute.ACCOUNT),
    PASSWORDS(AlphaSettingsRoute.PASSWORDS),
    UPDATES(AlphaSettingsRoute.UPDATES),
    PROVIDER_KEYS(AlphaSettingsRoute.PROVIDER_KEYS),
    LOCAL_AI(AlphaSettingsRoute.LOCAL_AI, NativeSettingsScreen.LOCAL_AI_TITLE, layer = NativeSettingsScreen.LOCAL_AI_LAYER),
    PHONE_USE(AlphaSettingsRoute.PHONE_USE, NativeSettingsScreen.Panel.PHONE_USE.title, NativeSettingsScreen.Panel.PHONE_USE),
    NOTIFICATIONS(AlphaSettingsRoute.NOTIFICATIONS, NativeSettingsScreen.NOTIFICATION_SUMMARIES, NativeSettingsScreen.Panel.NOTIFICATIONS),
    SANDBOXED_PLAY(AlphaSettingsRoute.SANDBOXED_PLAY, NativeSettingsScreen.PLAY_BUTTON, NativeSettingsScreen.Panel.SANDBOXED_PLAY),
    DEVICE_PRIVACY(DevicePrivacyRoute.ROUTE),
    THEMES(AlphaSettingsRoute.THEMES, NativeSettingsScreen.Panel.THEMES.title, NativeSettingsScreen.Panel.THEMES),
    LINUX_TERMINAL(AlphaSettingsRoute.LINUX_TERMINAL, NativeSettingsScreen.LINUX_TERMINAL_BUTTON, layer = NativeSettingsScreen.LINUX_TERMINAL_LAYER),
}

internal enum class SettingsHubLink(val destination: SettingsHubSection, val label: String = destination.label) {
    RESIDENT_AGENT(SettingsHubSection.LOCAL_AI, NativeSettingsScreen.RESIDENT_AGENT),
    ACCOUNT(SettingsHubSection.ACCOUNT),
    PASSWORDS(SettingsHubSection.PASSWORDS),
    UPDATES(SettingsHubSection.UPDATES),
    PROVIDER_KEYS(SettingsHubSection.PROVIDER_KEYS),
    LOCAL_AI(SettingsHubSection.LOCAL_AI),
    PHONE_USE(SettingsHubSection.PHONE_USE),
    NOTIFICATIONS(SettingsHubSection.NOTIFICATIONS),
    SANDBOXED_PLAY(SettingsHubSection.SANDBOXED_PLAY),
    DEVICE_PRIVACY(SettingsHubSection.DEVICE_PRIVACY),
    THEMES(SettingsHubSection.THEMES),
    LINUX_TERMINAL(SettingsHubSection.LINUX_TERMINAL),
}

internal class MountedSettingsHubLink(val link: SettingsHubLink)

sealed interface SettingsScreenFrame {
    val settingsChoices: List<NativeSettingsScreen.Choice>? get() = null
    fun describe(): ScreenSurface
}

internal data class DrawnSettingChoice(val choice: NativeSettingsScreen.Choice, val button: ScreenControl.Button? = null)

class SettingsHubFrame internal constructor(
    internal val visibleLinks: List<MountedSettingsHubLink>,
    private val navigate: suspend (SettingsHubFrame, SettingsHubSection) -> Boolean?,
) : SettingsScreenFrame {
    override fun describe() = ScreenSurface("settings", NativeSettingsScreen.HUB_LAYER, visibleLinks.map { mounted ->
        ScreenControl.Button(mounted.link.label) { navigate(this, mounted.link.destination) }
    })
}

internal class SettingsHubVisit(
    private val current: () -> Boolean,
    private val navigate: suspend (SettingsHubSection) -> Boolean?,
) {
    private data class Placement(val mounted: MountedSettingsHubLink, val visible: () -> Boolean)

    private val placements = mutableMapOf<SettingsHubLink, Placement>()
    private var displayed: SettingsHubFrame? = null

    fun placed(mounted: MountedSettingsHubLink, visible: () -> Boolean) {
        placements[mounted.link] = Placement(mounted, visible)
    }

    fun removed(mounted: MountedSettingsHubLink) {
        if (placements[mounted.link]?.mounted === mounted) placements.remove(mounted.link)
    }

    fun frame(): SettingsHubFrame? {
        val visible = if (current()) SettingsHubLink.entries.mapNotNull { link ->
            placements[link]?.takeIf { it.visible() }?.mounted
        } else emptyList()
        if (visible.isEmpty()) {
            displayed = null
        } else if (displayed?.visibleLinks != visible) {
            displayed = SettingsHubFrame(visible) { source, destination ->
                if (frame() === source) navigate(destination) else false
            }
        }
        return displayed
    }
}

internal class SettingsRouteFrames<Entry : Any> {
    private class Drawn<Entry>(val entry: Entry, val frame: () -> SettingsScreenFrame?)
    private class Presentation<Entry>(val generation: Long, val drawn: Drawn<Entry>? = null)
    private val presentation = MutableStateFlow(Presentation<Entry>(0))

    fun changed() {
        presentation.value = Presentation(presentation.value.generation + 1)
    }

    fun rendered(entry: Entry, frame: () -> SettingsScreenFrame?) {
        presentation.value = Presentation(presentation.value.generation, Drawn(entry, frame))
    }

    fun current(): SettingsScreenFrame? = presentation.value.drawn?.frame?.invoke()

    suspend fun confirm(
        entry: Entry,
        section: SettingsHubSection,
        resumed: Flow<Boolean>,
        stillCurrent: () -> Boolean,
    ): Boolean? {
        val generation = presentation.value.generation
        fun showsDestination(value: Presentation<Entry>): Boolean? {
            if (value.generation != generation || !stillCurrent()) return null
            val drawn = value.drawn?.takeIf { it.entry === entry }
            return (drawn?.frame?.invoke() as? SettingsDetailFrame)?.section == section
        }
        val settled = combine(presentation, resumed) { value, ready ->
            showsDestination(value)?.let { ready && it }
        }.first { it != false }
        return true.takeIf { settled == true && showsDestination(presentation.value) == true }
    }
}

internal class SettingsDetailVisit(
    private val section: SettingsHubSection,
    private val current: () -> Boolean,
    private val readChoices: () -> List<DrawnSettingChoice> = { emptyList() },
    private val readButtons: () -> List<ScreenControl.Button> = { emptyList() },
    private val resumed: () -> Boolean = current,
    private val back: () -> Boolean,
) {
    private var presented: SettingsDetailFrame? = null

    fun frame(): SettingsScreenFrame? {
        if (!current()) {
            presented = null
        } else {
            val choices = section.panel?.let { readChoices() }
            val buttons = readButtons()
            if (presented?.drawnChoices != choices || presented?.drawnButtons != buttons) {
                presented = SettingsDetailFrame(section, choices, buttons, current, resumed, back)
            }
        }
        return presented
    }
}

internal class UpdateRefreshVisit(
    private val foreground: () -> Any?,
    private val live: () -> SystemUpdatesUiState,
    private val refresh: () -> Deferred<SystemUpdatesUiState?>?,
) {
    private var drawn by mutableStateOf<SystemUpdatesUiState?>(null)
    private var visible by mutableStateOf<() -> Boolean>({ false })
    private var button: ScreenControl.Button? = null

    fun placed(visible: () -> Boolean) {
        this.visible = visible
    }

    fun rendered(state: SystemUpdatesUiState) {
        if (drawn === state) return
        drawn = state
        button = ScreenControl.Button(NativeSettingsScreen.REFRESH_UPDATE_STATUS) {
            val visit = foreground() ?: return@Button false
            if (drawn !== state || !canRefresh()) return@Button false
            val request = refresh() ?: return@Button false
            val result = try {
                request.await()
            } catch (_: CancellationException) {
                currentCoroutineContext().ensureActive()
                return@Button null
            } ?: return@Button null
            fun confirmed(): Boolean? = if (foreground() !== visit || !visible() || covered() || live() !== result) {
                null
            } else drawn === result
            if (snapshotFlow { confirmed() }.first { it != false } == true && confirmed() == true) true else null
        }
    }

    fun retire() {
        drawn = null
        visible = { false }
        button = null
    }

    fun covered() = live().rebootDialogVisible || drawn?.rebootDialogVisible == true

    fun buttons(): List<ScreenControl.Button> = if (canRefresh()) listOfNotNull(button) else emptyList()

    private fun canRefresh() = foreground() != null && visible() && drawn === live() && !covered() && !live().busy
}

internal class LocalAiRefreshVisit(
    private val current: () -> Boolean,
    private val refresh: () -> Deferred<LocalAiState?>?,
) {
    private var drawn by mutableStateOf<LocalAiState?>(null)
    private var visible by mutableStateOf<() -> Boolean>({ false })

    private val refreshButton = ScreenControl.Button(NativeSettingsScreen.REFRESH_LOCAL_AI_STATUS) {
        if (!canRefresh()) return@Button false
        val response = refresh()?.await() ?: return@Button false
        snapshotFlow {
            if (!current() || !visible()) null else drawn == response
        }.first { it != false }
    }

    fun placed(visible: () -> Boolean) {
        this.visible = visible
    }

    fun rendered(state: LocalAiState) {
        drawn = state
    }

    fun retire() {
        drawn = null
        visible = { false }
    }

    fun buttons(): List<ScreenControl.Button> = if (canRefresh()) listOf(refreshButton) else emptyList()

    private fun canRefresh(): Boolean = current() && visible() && drawn?.let { it.brokerConnected && !it.busy } == true
}

internal class LinuxTerminalStatusRead(
    val avf: Deferred<AvfTerminalState?>,
    val bridge: Deferred<LinuxCliBridgeState?>?,
)

internal class LinuxTerminalRefreshVisit(
    private val current: () -> Boolean,
    private val refresh: () -> LinuxTerminalStatusRead,
) {
    private var drawn by mutableStateOf<Pair<AvfTerminalState, LinuxCliBridgeState>?>(null)
    private var visible by mutableStateOf<() -> Boolean>({ false })
    private var requested by mutableStateOf<LinuxTerminalStatusRead?>(null)

    private val refreshButton = ScreenControl.Button(NativeSettingsScreen.REFRESH_LINUX_TERMINAL_STATUS) {
        if (!canRefresh()) return@Button false
        val request = refreshStatus()
        val bridge = request.bridge ?: return@Button null
        val avf = request.avf.await() ?: return@Button null
        val bridgeStatus = bridge.await() ?: return@Button null
        val expected = avf to bridgeStatus
        fun confirmed(): Boolean? = if (requested !== request || !canRefresh()) null else drawn == expected
        if (snapshotFlow { confirmed() }.first { it != false } == true && confirmed() == true) true else null
    }

    fun refreshStatus(): LinuxTerminalStatusRead = refresh().also { requested = it }

    fun placed(visible: () -> Boolean) {
        this.visible = visible
    }

    fun rendered(avf: AvfTerminalState, bridge: LinuxCliBridgeState) {
        drawn = avf to bridge
    }

    fun retire() {
        drawn = null
        visible = { false }
        requested = null
    }

    fun buttons(): List<ScreenControl.Button> = if (canRefresh()) listOf(refreshButton) else emptyList()

    private fun canRefresh(): Boolean = current() && visible() && drawn != null
}

internal class LocalAiMeteredConfirmationVisit(
    private val current: () -> Boolean,
    private val liveState: () -> LocalAiState,
    val dismiss: (LocalAiMeteredPrompt) -> Boolean,
) {
    private var retired by mutableStateOf(false)
    var drawnPrompt by mutableStateOf<LocalAiMeteredPrompt?>(null)
    var heading by mutableStateOf<Placement?>(null)
    var card by mutableStateOf<Card?>(null)

    fun retire() { retired = true }

    fun covers() = liveState().meteredPrompt != null || drawnPrompt != null || heading != null || card != null

    fun frame(): SettingsScreenFrame? = card?.takeIf {
        val state = liveState()
        val drawnHeading = heading ?: return@takeIf false
        isCurrent() && state.meteredPrompt === it.prompt && drawnPrompt === it.prompt && !state.busy &&
            drawnHeading.prompt === it.prompt && drawnHeading.visible() && it.visible()
    }

    internal class Placement(val prompt: LocalAiMeteredPrompt) {
        var visible by mutableStateOf<() -> Boolean>({ false })
    }

    inner class Card(val prompt: LocalAiMeteredPrompt) : SettingsScreenFrame {
        var visible by mutableStateOf<() -> Boolean>({ false })
        private val cancel = ScreenControl.Button(NativeSettingsScreen.LOCAL_AI_METERED_CANCEL) {
            if (frame() !== this || !dismiss(prompt)) return@Button false
            if (snapshotFlow { dismissed() }.first { it != null } == true && dismissed() == true) true else null
        }

        override fun describe() = ScreenSurface("settings", NativeSettingsScreen.LOCAL_AI_METERED_LAYER, listOf(cancel))

        private fun dismissed(): Boolean? {
            val visiblePrompt = drawnPrompt
            val pending = liveState().meteredPrompt
            return when {
                !isCurrent() || (pending != null && pending !== prompt) ||
                    (visiblePrompt != null && visiblePrompt !== prompt) -> false
                pending == null && visiblePrompt == null && heading?.prompt !== prompt && card !== this -> true
                else -> null
            }
        }
    }

    private fun isCurrent() = !retired && current()
}

internal class SettingsProfilePreviewVisit {
    var heading by mutableStateOf<Long?>(null)
    private var presented: SettingsProfilePreviewFrame? = null

    fun frame(preview: ProfilePreviewState?, cancel: ScreenControl.Button?): SettingsScreenFrame? {
        val publicPreview = preview?.let { NativeSettingsScreen.ProfilePreview.forProfile(it.profileId) }
        if (preview == null || preview.visit != heading || publicPreview == null || cancel == null ||
            cancel.label != NativeSettingsScreen.CANCEL_PREVIEW) {
            presented = null
        } else if (presented?.visit != preview.visit || presented?.cancel !== cancel) {
            presented = SettingsProfilePreviewFrame(preview.visit, publicPreview.layer, cancel)
        }
        return presented
    }
}

private class SettingsProfilePreviewFrame(
    val visit: Long,
    private val layer: String,
    val cancel: ScreenControl.Button,
) : SettingsScreenFrame {
    override fun describe() = ScreenSurface("settings", layer, listOf(cancel))
}

private class SettingsDetailFrame(
    val section: SettingsHubSection,
    val drawnChoices: List<DrawnSettingChoice>?,
    val drawnButtons: List<ScreenControl.Button>,
    private val current: () -> Boolean,
    private val resumed: () -> Boolean,
    private val back: () -> Boolean,
) : SettingsScreenFrame {
    override val settingsChoices get() = drawnChoices?.map { it.choice }

    override fun describe() = ScreenSurface("settings", section.layer, buildList {
        add(ScreenControl.Button("Back") { back() })
        addAll(drawnButtons)
        drawnChoices.orEmpty().mapNotNull { it.button }.forEach { button ->
            add(ScreenControl.Button(button.label) {
                if (!current()) false else button.press().takeIf { resumed() }
            })
        }
    })
}
