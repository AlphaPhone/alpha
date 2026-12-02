alpha_sandboxed_play_dir := $(patsubst %/,%,$(dir $(lastword $(MAKEFILE_LIST))))
ifneq ($(wildcard packages/apps/GmsCompat/Android.bp),)
PRODUCT_PACKAGES += \
    GmsCompat \
    GmsCompatLib \
    GmsCompatConfig
endif
PRODUCT_PACKAGES += \
    AlphaPlayInstaller \
    AlphaPlayInstallerPrivappPermissions \
    AlphaWebViewConfigOverlay
