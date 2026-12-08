package ai.alphacompute.os.settings

import ai.alphacompute.ipc.NativeSettingsScreen
import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.nativeapp.common.screen.ScreenSurface
import ai.alphacompute.nativeipc.ProfilePreviewState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
internal enum class SettingsHubSection(
    val route: String,
    val label: String,
    val panel: NativeSettingsScreen.Panel? = null,
    val layer: String = panel?.layer ?: "settings-os-$route",
) {
    LOCAL_AI(AlphaSettingsRoute.LOCAL_AI, NativeSettingsScreen.LOCAL_AI_TITLE, layer = NativeSettingsScreen.LOCAL_AI_LAYER),
    PHONE_USE(AlphaSettingsRoute.PHONE_USE, "Phone Use & APK Control", NativeSettingsScreen.Panel.PHONE_USE),
    NOTIFICATIONS(AlphaSettingsRoute.NOTIFICATIONS, NativeSettingsScreen.NOTIFICATION_SUMMARIES, NativeSettingsScreen.Panel.NOTIFICATIONS),
    SANDBOXED_PLAY(AlphaSettingsRoute.SANDBOXED_PLAY, "Sandboxed Google Play", NativeSettingsScreen.Panel.SANDBOXED_PLAY),
    THEMES(AlphaSettingsRoute.THEMES, NativeSettingsScreen.Panel.THEMES.title, NativeSettingsScreen.Panel.THEMES),
    LINUX_TERMINAL(AlphaSettingsRoute.LINUX_TERMINAL, NativeSettingsScreen.LINUX_TERMINAL_BUTTON, layer = NativeSettingsScreen.LINUX_TERMINAL_LAYER),
}

sealed interface SettingsScreenFrame {
    val settingsChoices: List<NativeSettingsScreen.Choice>? get() = null
    fun describe(): ScreenSurface
}

internal data class DrawnSettingChoice(val choice: NativeSettingsScreen.Choice, val button: ScreenControl.Button? = null)

class SettingsHubFrame internal constructor(
    internal val visibleSections: List<SettingsHubSection>,
    private val navigate: (SettingsHubSection) -> Boolean,
) : SettingsScreenFrame {
    override fun describe() = ScreenSurface("settings", NativeSettingsScreen.HUB_LAYER, visibleSections.map { section ->
        ScreenControl.Button(section.label) { navigate(section) }
    })
}

internal class SettingsHubVisit(
    private val current: () -> Boolean,
    private val navigate: (SettingsHubSection) -> Boolean,
) {
    private val visibility = mutableMapOf<SettingsHubSection, () -> Boolean>()
    private var displayed: SettingsHubFrame? = null

    fun placed(section: SettingsHubSection, visible: () -> Boolean) {
        visibility[section] = visible
    }

    fun frame(): SettingsHubFrame? {
        val visible = if (current()) SettingsHubSection.entries.filter { visibility[it]?.invoke() == true } else emptyList()
        if (visible.isEmpty()) {
            displayed = null
        } else if (displayed?.visibleSections != visible) {
            displayed = SettingsHubFrame(visible, navigate)
        }
        return displayed
    }
}

internal class SettingsDetailVisit(
    private val section: SettingsHubSection,
    private val current: () -> Boolean,
    private val readChoices: () -> List<DrawnSettingChoice> = { emptyList() },
    private val resumed: () -> Boolean = current,
    private val back: () -> Boolean,
) {
    private var presented: SettingsDetailFrame? = null

    fun frame(): SettingsScreenFrame? {
        if (!current()) {
            presented = null
        } else {
            val choices = section.panel?.let { readChoices() }
            if (presented == null || presented?.drawnChoices != choices) presented = SettingsDetailFrame(section, choices, current, resumed, back)
        }
        return presented
    }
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
    private val section: SettingsHubSection,
    val drawnChoices: List<DrawnSettingChoice>?,
    private val current: () -> Boolean,
    private val resumed: () -> Boolean,
    private val back: () -> Boolean,
) : SettingsScreenFrame {
    override val settingsChoices get() = drawnChoices?.map { it.choice }

    override fun describe() = ScreenSurface("settings", section.layer, buildList {
        add(ScreenControl.Button("Back") { back() })
        drawnChoices.orEmpty().mapNotNull { it.button }.forEach { button ->
            add(ScreenControl.Button(button.label) {
                if (!current()) false else button.press().takeIf { resumed() }
            })
        }
    })
}
