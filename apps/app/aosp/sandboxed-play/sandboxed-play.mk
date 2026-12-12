alpha_sandboxed_play_dir := $(patsubst %/,%,$(dir $(lastword $(MAKEFILE_LIST))))
ifneq ($(wildcard packages/apps/GmsCompat/Android.bp),)
PRODUCT_PACKAGES += \
    GmsCompat \
    GmsCompatLib \
    GmsCompatConfig
PRODUCT_ARTIFACT_PATH_REQUIREMENT_ALLOWED_LIST += \
    system/app/GmsCompat/GmsCompat.apk \
    system/app/GmsCompatConfig/GmsCompatConfig.apk \
    system/app/GmsCompatLib/GmsCompatLib.apk \
    system/etc/default-permissions/app.grapheneos.gmscompat.xml \
    system/etc/sysconfig/app.grapheneos.gmscompat.xml
endif
PRODUCT_PACKAGES += \
    AlphaPlayInstaller \
    AlphaPlayInstallerPrivappPermissions \
    AlphaWebViewConfigOverlay
