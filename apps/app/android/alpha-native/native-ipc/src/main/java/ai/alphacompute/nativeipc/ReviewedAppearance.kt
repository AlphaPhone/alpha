package ai.alphacompute.nativeipc

import ai.alphacompute.nativeui.theme.AlphaThemeMode

/** Uses the same observed outcome as the Settings picker, including partial-overlay failures. */
fun AlphaThemeOverlayController.applyReviewedAppearance(mode: AlphaThemeMode): Boolean =
    selectTheme(mode).confirmsTheme(mode, localOnly = false)
