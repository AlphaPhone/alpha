package ai.alphacompute.nativeipc

import ai.alphacompute.nativeui.theme.AlphaThemeMode

/** Returns whether a reviewed system appearance change can confirm before claiming or mutating preferences. */
fun AlphaThemeOverlayController.canApplyReviewedAppearance(mode: AlphaThemeMode): Boolean =
    canConfirmReviewedAppearance(mode)

/** Uses the same observed outcome as the Settings picker, including partial-overlay failures. */
fun AlphaThemeOverlayController.applyReviewedAppearance(mode: AlphaThemeMode): Boolean =
    canConfirmReviewedAppearance(mode) && selectTheme(mode).confirmsTheme(mode, localOnly = false)
