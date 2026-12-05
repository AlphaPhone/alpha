package ai.alphacompute.os.settings

import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.nativeapp.common.screen.ScreenSurface

// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
internal enum class SettingsHubSection(val route: String, val label: String) {
    PHONE_USE(AlphaSettingsRoute.PHONE_USE, "Phone Use & APK Control"),
    NOTIFICATIONS(AlphaSettingsRoute.NOTIFICATIONS, "Notification summaries"),
    SANDBOXED_PLAY(AlphaSettingsRoute.SANDBOXED_PLAY, "Sandboxed Google Play"),
    THEMES(AlphaSettingsRoute.THEMES, "Themes & navigation"),
}

class SettingsHubFrame internal constructor(
    internal val visibleSections: List<SettingsHubSection>,
    private val navigate: (SettingsHubSection) -> Boolean,
) {
    internal fun describe() = ScreenSurface("settings", "settings-os-hub", visibleSections.map { section ->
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
