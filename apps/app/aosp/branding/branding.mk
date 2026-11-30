# Alpha product visuals and navigation policy; retain factory hardware overlays.
alpha_branding_dir := $(patsubst %/,%,$(dir $(lastword $(MAKEFILE_LIST))))
# Preserve secure-camera defaults when the staged secure-camera overlay is present.
ifneq ($(wildcard vendor/alphaphone/secure-camera/overlay),)
PRODUCT_ENFORCE_RRO_EXCLUDED_OVERLAYS += vendor/alphaphone/secure-camera/overlay
endif
PRODUCT_PACKAGES += AlphaFrameworkOverlay AlphaSystemUIOverlay AlphaSettingsOverlay AlphaSettingsProviderOverlay AlphaNavigationOverlay
PRODUCT_PRODUCT_PROPERTIES += ro.boot.vendor.overlay.theme=com.android.internal.systemui.navbar.gestural
# LatinIME private style attributes are compiled inside the keyboard APK.
PRODUCT_PACKAGE_OVERLAYS += $(alpha_branding_dir)/keyboard-overlay
PRODUCT_ENFORCE_RRO_EXCLUDED_OVERLAYS += $(alpha_branding_dir)/keyboard-overlay
ifneq ($(wildcard $(alpha_branding_dir)/generated/bootanimation.zip),)
PRODUCT_COPY_FILES += \
    $(alpha_branding_dir)/generated/bootanimation.zip:$(TARGET_COPY_OUT_PRODUCT)/media/bootanimation.zip \
    $(alpha_branding_dir)/generated/bootanimation.zip:$(TARGET_COPY_OUT_PRODUCT)/media/bootanimation-dark.zip
endif
