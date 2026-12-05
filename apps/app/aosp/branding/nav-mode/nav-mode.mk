# Toggleable Alpha navigation policy overlays (mutable RROs over Launcher3).
# Stock Android Recents gestures remain enabled by default; users can toggle
# focused Home+Back at runtime via OverlayManager without hand-patching AOSP.
PRODUCT_PACKAGES += \
    AlphaNavModeStockRecentsOverlay \
    AlphaNavModeFocusedHomeBackOverlay
