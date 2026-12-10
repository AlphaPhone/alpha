# Pinned HeliBoard OLED keyboard module for Alpha OS (preserves LatinIME fallback).
alpha_heliboard_dir := $(patsubst %/,%,$(dir $(lastword $(MAKEFILE_LIST))))
ifneq ($(wildcard external/heliboard/Android.bp),)
PRODUCT_PACKAGES += \
    HeliBoard \
    AlphaHeliBoardImeOverlay \
    AlphaHeliBoardOledOverlay \
    AlphaHeliBoardLicenseNotice
endif
