package ai.alphacompute.ipc;

import android.app.NotificationManager;
import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.os.Build;
import java.util.List;
import org.json.JSONException;
import org.json.JSONObject;

public final class SystemAudioControls {
    private static final AudioAttributes ALARM_ATTRIBUTES = new AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ALARM)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
        .build();

    private SystemAudioControls() {}

    public static JSONObject setVolume(Context context, JSONObject options) throws JSONException {
        String name = options.getString("stream");
        int stream = androidStream(name);
        Object requested = options.get("volume");
        AudioManager audio = manager(context);
        if (!(requested instanceof Number number) || number.doubleValue() != number.intValue()
            || number.intValue() < 0 || number.intValue() > audio.getStreamMaxVolume(stream)) {
            throw new IllegalArgumentException("Invalid volume level");
        }
        int flags = options.optBoolean("showUi", false) ? AudioManager.FLAG_SHOW_UI : 0;
        try {
            audio.setStreamVolume(stream, number.intValue(), flags);
            if (stream == AudioManager.STREAM_RING && number.intValue() > 0 && audio.getRingerMode() == AudioManager.RINGER_MODE_SILENT) {
                audio.setRingerMode(AudioManager.RINGER_MODE_NORMAL);
            }
        } catch (SecurityException failure) {
            if (stream != AudioManager.STREAM_RING || !missingPolicyAccess(context)) throw failure;
            return levels(name, audio, stream).put("muted", audio.isStreamMute(stream)).put("policyAccessRequired", true);
        }
        return levels(name, audio, stream).put("muted", streamMuted(audio, stream));
    }

    public static JSONObject setStreamMuted(Context context, JSONObject options) throws JSONException {
        String name = options.getString("stream");
        int stream = androidStream(name);
        if (!(options.get("muted") instanceof Boolean muted)) throw new IllegalArgumentException("Invalid mute setting");
        AudioManager audio = manager(context);
        if (stream == AudioManager.STREAM_RING) {
            int wanted = muted ? AudioManager.RINGER_MODE_SILENT : AudioManager.RINGER_MODE_NORMAL;
            try {
                if (audio.getRingerMode() != wanted) audio.setRingerMode(wanted);
            } catch (SecurityException failure) {
                if (!missingPolicyAccess(context)) throw failure;
                return levels(name, audio, stream).put("muted", silent(audio)).put("policyAccessRequired", true);
            }
        } else if (streamMuted(audio, stream) != muted) {
            if (stream == AudioManager.STREAM_ALARM) {
                setAlarmMuted(audio, muted);
            } else {
                audio.adjustStreamVolume(stream, muted ? AudioManager.ADJUST_MUTE : AudioManager.ADJUST_UNMUTE, 0);
            }
        }
        boolean observed = stream == AudioManager.STREAM_RING ? silent(audio) : streamMuted(audio, stream);
        return levels(name, audio, stream).put("muted", observed);
    }

    private static void setAlarmMuted(AudioManager audio, boolean muted) {
        int stream = AudioManager.STREAM_ALARM;
        int minimum = audio.getStreamMinVolume(stream);
        if (muted && minimum != 0) return;
        int previous = audio.getStreamVolume(stream);
        audio.adjustStreamVolume(stream, muted ? AudioManager.ADJUST_MUTE : AudioManager.ADJUST_UNMUTE, 0);
        if (streamMuted(audio, stream) == muted) return;
        audio.setStreamVolume(stream, muted ? 0 : Math.max(1, minimum), 0);
        if (muted && !streamMuted(audio, stream) && audio.getStreamVolume(stream) == 0) {
            audio.setStreamVolume(stream, previous, 0);
        }
    }

    private static boolean streamMuted(AudioManager audio, int stream) {
        if (audio.isStreamMute(stream)) return true;
        if (stream != AudioManager.STREAM_ALARM || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU
            || audio.getStreamMinVolume(stream) != 0 || audio.getStreamVolume(stream) != 0) return false;
        try {
            List<AudioDeviceInfo> outputs = audio.getAudioDevicesForAttributes(ALARM_ATTRIBUTES);
            return !outputs.isEmpty() && outputs.stream().allMatch(output -> silentAlarmOutput(audio, output));
        } catch (IllegalArgumentException | SecurityException unavailable) {
            return false;
        }
    }

    @android.annotation.SuppressLint("WrongConstant")
    private static boolean silentAlarmOutput(AudioManager audio, AudioDeviceInfo output) {
        int type = output.getType();
        if (!output.isSink() || type == AudioDeviceInfo.TYPE_BUILTIN_MIC || type == AudioDeviceInfo.TYPE_FM_TUNER
            || type == AudioDeviceInfo.TYPE_TV_TUNER || type == AudioDeviceInfo.TYPE_UNKNOWN) return false;
        return audio.getStreamVolumeDb(AudioManager.STREAM_ALARM, 0, type) == Float.NEGATIVE_INFINITY;
    }

    private static boolean silent(AudioManager audio) {
        return audio.getRingerMode() == AudioManager.RINGER_MODE_SILENT && audio.isStreamMute(AudioManager.STREAM_RING);
    }

    private static boolean missingPolicyAccess(Context context) {
        NotificationManager notifications = context.getSystemService(NotificationManager.class);
        return notifications != null && !notifications.isNotificationPolicyAccessGranted();
    }

    private static int androidStream(String name) {
        return switch (name) {
            case "music" -> AudioManager.STREAM_MUSIC;
            case "ring" -> AudioManager.STREAM_RING;
            case "alarm" -> AudioManager.STREAM_ALARM;
            default -> throw new IllegalArgumentException("Unknown audio stream");
        };
    }

    private static AudioManager manager(Context context) {
        AudioManager audio = context.getSystemService(AudioManager.class);
        if (audio == null) throw new IllegalStateException("Android audio is unavailable");
        return audio;
    }

    private static JSONObject levels(String name, AudioManager audio, int stream) throws JSONException {
        return new JSONObject()
            .put("stream", name)
            .put("current", audio.getStreamVolume(stream))
            .put("max", audio.getStreamMaxVolume(stream));
    }
}
