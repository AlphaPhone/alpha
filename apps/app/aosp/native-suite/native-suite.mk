# Alpha NEXT pure native Kotlin + Jetpack Compose Material 3 APK suite.
# Staged alongside Phase 1 (control-bridge, notification-assistant, sandboxed-play,
# launcher3, themes) when --with-native-ui is enabled in apps/app/scripts/aosp.ts.
alpha_native_suite_dir := $(patsubst %/,%,$(dir $(lastword $(MAKEFILE_LIST))))

PRODUCT_PACKAGES += \
    AlphaOsSettings \
    AlphaOverlay \
    AlphaAssistant \
    AlphaNativePhone \
    AlphaMessages \
    AlphaNotes \
    AlphaNativeSuitePrivappPermissions
