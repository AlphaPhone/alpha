alpha_required_updater_inputs := \
    vendor/alphaphone/enrollment.json \
    vendor/alphaphone/system-update-enrollment/enrollment.mk \
    vendor/alphaphone/system-update-enrollment/releasekey.x509.pem \
    vendor/alphaphone/system-update-enrollment/overlay/vendor/alphaphone/system-updater/res/values/config.xml

alpha_verified_updater_inputs := $(foreach file,$(alpha_required_updater_inputs),$(if $(wildcard $(file)),,$(error Alpha Pixel requires verified OS updater enrollment from pnpm aosp stage. Missing $(file))))
