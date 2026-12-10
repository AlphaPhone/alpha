# Pinned Seedvault encrypted backup module for Alpha OS (Android 17).
alpha_seedvault_dir := $(patsubst %/,%,$(dir $(lastword $(MAKEFILE_LIST))))
ifneq ($(wildcard external/seedvault/Android.bp),)
PRODUCT_PACKAGES += \
    Seedvault \
    LocalContactsBackup \
    AlphaSeedvaultPrivappPermissions \
    AlphaSeedvaultSysconfig \
    AlphaSeedvaultBackupOverlay
endif
