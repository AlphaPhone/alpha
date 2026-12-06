package ai.alphacompute.os.settings

import ai.alphacompute.ipc.NativeThemeScreen
import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.nativeapp.common.screen.ScreenSurface

// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
internal enum class SettingsHubSection(val route: String, val label: String) {
    PHONE_USE(AlphaSettingsRoute.PHONE_USE, "Phone Use & APK Control"),
    NOTIFICATIONS(AlphaSettingsRoute.NOTIFICATIONS, "Notification summaries"),
    SANDBOXED_PLAY(AlphaSettingsRoute.SANDBOXED_PLAY, "Sandboxed Google Play"),
    THEMES(AlphaSettingsRoute.THEMES, NativeThemeScreen.TITLE),
}

sealed interface SettingsScreenFrame {
    val themeChoices: List<NativeThemeScreen.Choice>? get() = null
    fun describe(): ScreenSurface
}

class SettingsHubFrame internal constructor(
    internal val visibleSections: List<SettingsHubSection>,
    private val navigate: (SettingsHubSection) -> Boolean,
) : SettingsScreenFrame {
    override fun describe() = ScreenSurface("settings", "settings-os-hub", visibleSections.map { section ->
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
    private val readThemeChoices: () -> List<NativeThemeScreen.Choice> = { emptyList() },
    private val back: () -> Boolean,
) {
    private var presented: SettingsDetailFrame? = null

    fun frame(): SettingsScreenFrame? {
        if (!current()) {
            presented = null
        } else {
            val choices = if (section == SettingsHubSection.THEMES) readThemeChoices() else null
            if (presented == null || presented?.themeChoices != choices) presented = SettingsDetailFrame(section, choices, back)
        }
        return presented
    }
}

private class SettingsDetailFrame(
    private val section: SettingsHubSection,
    override val themeChoices: List<NativeThemeScreen.Choice>?,
    private val back: () -> Boolean,
) : SettingsScreenFrame {
    override fun describe() = ScreenSurface("settings", "settings-os-${section.route}", listOf(ScreenControl.Button("Back", back)))
}
