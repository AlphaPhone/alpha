alpha_notification_assistant_dir := $(patsubst %/,%,$(dir $(lastword $(MAKEFILE_LIST))))
PRODUCT_PACKAGES += \
    AlphaNotificationAssistant \
    AlphaNotificationAssistantPrivappPermissions \
    AlphaNotificationAssistantOverlay
SYSTEM_EXT_PRIVATE_SEPOLICY_DIRS += $(alpha_notification_assistant_dir)/sepolicy
