LOCAL_PATH := $(call my-dir)
ifeq ($(TARGET_PRODUCT),alpha_stallion_phone)
$(call add-radio-file,alpha-stallion-stock-firmware.avbmeta)
$(PRODUCT_OUT)/vbmeta.img: $(LOCAL_PATH)/alpha-stallion-stock-firmware.avbmeta
endif
