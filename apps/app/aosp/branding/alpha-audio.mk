# Alpha minimalist sound pack (AOSP default ringtone, notification, and alarm).
alpha_audio_dir := $(patsubst %/,%,$(dir $(lastword $(MAKEFILE_LIST))))

PRODUCT_COPY_FILES += \
    $(alpha_audio_dir)/audio/Alpha_Ringtone.ogg:$(TARGET_COPY_OUT_PRODUCT)/media/audio/ringtones/Alpha_Ringtone.ogg \
    $(alpha_audio_dir)/audio/Alpha_Notification.ogg:$(TARGET_COPY_OUT_PRODUCT)/media/audio/notifications/Alpha_Notification.ogg \
    $(alpha_audio_dir)/audio/Alpha_Alarm.ogg:$(TARGET_COPY_OUT_PRODUCT)/media/audio/alarms/Alpha_Alarm.ogg

PRODUCT_PRODUCT_PROPERTIES += \
    ro.config.ringtone=Alpha_Ringtone.ogg \
    ro.config.notification_sound=Alpha_Notification.ogg \
    ro.config.alarm_alert=Alpha_Alarm.ogg
