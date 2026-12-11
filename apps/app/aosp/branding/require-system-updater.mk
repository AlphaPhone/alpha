alpha_updater_receipt := vendor/alphaphone/enrollment.json
alpha_updater_product := vendor/alphaphone/alpha_stallion_phone.mk
alpha_enrolled_files := \
    vendor/alphaphone/system-update-enrollment/enrollment.mk \
    vendor/alphaphone/system-update-enrollment/releasekey.x509.pem \
    vendor/alphaphone/system-update-enrollment/overlay/vendor/alphaphone/system-updater/res/values/config.xml
alpha_required_updater_inputs := $(alpha_updater_receipt) $(alpha_updater_product) $(alpha_enrolled_files)

alpha_verified_updater_inputs := $(foreach file,$(alpha_required_updater_inputs),$(if $(wildcard $(file)),,$(error Alpha Pixel requires verified OS updater enrollment from pnpm aosp stage. Missing $(file))))
alpha_tracked_updater_inputs := $(KATI_extra_file_deps $(alpha_required_updater_inputs))
alpha_updater_integrity := $(shell python3 -I -c 'import hashlib, json, pathlib, sys; \
    receipt = json.loads(pathlib.Path("$(alpha_updater_receipt)").read_bytes()); \
    files = receipt["files"]; \
    matches = lambda path, digest: hashlib.sha256(pathlib.Path(path).read_bytes()).hexdigest() == digest; \
    sys.exit(0 if receipt["outcome"] == "EnrollmentWritten" and receipt["productMakefile"] == "$(alpha_updater_product)" \
    and matches("$(alpha_updater_product)", receipt["productMakefileAfter"]) and set(files) == set("$(alpha_enrolled_files)".split()) \
    and all(matches(path, digest) for path, digest in files.items()) else 1)' && printf verified)
ifneq ($(alpha_updater_integrity),verified)
alpha_invalid_updater := $(error Alpha Pixel OS updater inputs differ from the verified enrollment. Restage the product)
endif
