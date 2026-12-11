# Alpha NEXT pure native Kotlin + Jetpack Compose Material 3 APK suite.
alpha_native_suite_dir := $(patsubst %/,%,$(dir $(lastword $(MAKEFILE_LIST))))
include vendor/alphaphone/brand/image-features/require-system-updater.mk

PRODUCT_PACKAGES += \
    AlphaOsSettings \
    AlphaOverlay \
    AlphaAssistant \
    AlphaNativePhone \
    AlphaMessages \
    AlphaNotes \
    AlphaContacts \
    AlphaBrowser \
    AlphaInbox \
    AlphaTelegram \
    AlphaSlack \
    AlphaSignal \
    AlphaCalendar \
    AlphaClock \
    AlphaReminders \
    AlphaCamera \
    AlphaPhotos \
    AlphaMaps \
    AlphaFiles \
    AlphaWorkflows \
    AlphaWallet \
    AlphaNativeSuitePrivappPermissions \
    AlphaNativeSuiteDefaultPermissions
