package ai.alphacompute.alphaphone;

import ai.alphacompute.alphaphone.ipc.AlphaPreferencesProvider;
import ai.alphacompute.alphaphone.overlay.AlphaDisplayRequest;
import ai.alphacompute.ipc.AlphaIpcContract;
import ai.eliza.plugins.signin.CredentialReader;
import ai.eliza.plugins.signin.DeviceCustody;
import ai.eliza.plugins.system.SystemDeviceReader;
import ai.eliza.plugins.system.SystemFacts;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;
import android.os.PowerManager;
import java.util.Locale;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Reads bounded live device status (battery, volumes, appearance, account, app build) for turn context. */
public final class AlphaHeadlessPhoneStatus {
    private static final String PREF_ACCOUNT_EMAIL = "alpha.account.email";
    private static final String PREF_ACCOUNT_CONTACT = "alpha.account.contact";

    private AlphaHeadlessPhoneStatus() {}

    /** Builds the {@code metadata.phoneStatus} JSON object for Headless Core turns, omitting unreadable fields. */
    public static JSONObject readPhoneStatusJson(Context context) {
        if (context == null) return null;
        Context appContext = context.getApplicationContext();
        JSONObject status = new JSONObject();
        try {
            JSONObject battery = readBatteryJson(appContext);
            if (battery != null) {
                status.put("battery", battery);
            }
            JSONArray volumes = readVolumesJson(appContext);
            if (volumes != null && volumes.length() > 0) {
                status.put("volumes", volumes);
            }
            int size = AlphaDisplayRequest.readTextSize(appContext);
            if (size > 0) status.put("textSize", size);
            String appearance = readAppearance(appContext);
            if (appearance != null) {
                status.put("appearance", appearance);
            }
            JSONObject account = readAccountJson(appContext);
            if (account != null) {
                status.put("account", account);
            }
            JSONObject app = readAppJson();
            if (app != null) {
                status.put("app", app);
            }
        } catch (JSONException | RuntimeException ignored) {
        }
        return status.length() > 0 ? status : null;
    }

    static JSONObject buildBatteryJson(Integer percent, Boolean charging, Boolean plugged, Boolean powerSave)
        throws JSONException {
        if (percent == null || percent < 0 || percent > 100) return null;
        JSONObject out = new JSONObject().put("percent", percent.intValue());
        if (charging != null) out.put("charging", charging.booleanValue());
        if (plugged != null) out.put("plugged", plugged.booleanValue());
        if (powerSave != null) out.put("powerSave", powerSave.booleanValue());
        return out;
    }

    static int volumePercent(int current, int max) {
        if (max <= 0 || current < 0 || current > max) return -1;
        return Math.max(0, Math.min(100, Math.round((current * 100f) / (float) max)));
    }

    static String mapAppearance(String rawThemeMode) {
        if (rawThemeMode == null || rawThemeMode.isBlank()) return null;
        String candidate = rawThemeMode.trim();
        if (candidate.startsWith("{")) {
            try {
                JSONObject json = new JSONObject(candidate);
                for (String key : new String[] { "appearance", "theme", "mode" }) {
                    String value = json.optString(key, "").trim();
                    if (!value.isEmpty()) {
                        candidate = value;
                        break;
                    }
                }
            } catch (JSONException ignored) {
                return null;
            }
        }
        String lower = candidate.trim().toLowerCase(Locale.ROOT);
        if ("light".equals(lower) || "crisp_light".equals(lower) || "crisp-light".equals(lower)) {
            return "light";
        }
        if ("system".equals(lower) || "material_you".equals(lower) || "material-you".equals(lower)) {
            return "system";
        }
        if ("dark".equals(lower) || "ink_dark".equals(lower) || "ink-dark".equals(lower)
            || "tokyo_night".equals(lower) || "tokyo-night".equals(lower)
            || "alpha_ink".equals(lower) || "alpha-ink".equals(lower) || "amoled".equals(lower)) {
            return "dark";
        }
        return "dark";
    }

    static String mapVolumeStream(String androidStream) {
        if (androidStream == null) return null;
        return switch (androidStream.trim().toLowerCase(Locale.ROOT)) {
            case "music", "media" -> "media";
            case "ring" -> "ring";
            case "alarm" -> "alarm";
            default -> null;
        };
    }

    private static JSONObject readBatteryJson(Context appContext) {
        Integer percent = null;
        Boolean charging = null;
        Boolean plugged = null;
        Boolean powerSave = null;
        try {
            Map<String, Object> facts = SystemFacts.read(appContext);
            if (facts != null) {
                Object rawPercent = facts.get("batteryPercent");
                if (rawPercent instanceof Number num) {
                    int value = num.intValue();
                    if (value >= 0 && value <= 100) percent = value;
                }
                if (facts.get("charging") instanceof Boolean b) charging = b;
                if (facts.get("plugged") instanceof Boolean b) plugged = b;
                if (facts.get("powerSave") instanceof Boolean b) powerSave = b;
            }
        } catch (RuntimeException ignored) {
        }
        if (percent == null || charging == null || plugged == null) {
            try {
                BatteryManager manager = appContext.getSystemService(BatteryManager.class);
                if (manager != null) {
                    if (percent == null) {
                        int capacity = manager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
                        if (capacity >= 0 && capacity <= 100) percent = capacity;
                    }
                    if (charging == null) {
                        charging = manager.isCharging();
                    }
                }
            } catch (RuntimeException ignored) {
            }
            try {
                Intent sticky = appContext.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
                if (sticky != null) {
                    if (percent == null) {
                        int level = sticky.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                        int scale = sticky.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
                        if (level >= 0 && scale > 0) {
                            int computed = Math.round((level * 100f) / (float) scale);
                            if (computed >= 0 && computed <= 100) percent = computed;
                        }
                    }
                    if (plugged == null) {
                        int plugFlags = sticky.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1);
                        if (plugFlags >= 0) {
                            plugged = plugFlags != 0;
                        }
                    }
                    if (charging == null) {
                        int status = sticky.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
                        if (status >= 0) {
                            charging = status == BatteryManager.BATTERY_STATUS_CHARGING;
                        }
                    }
                }
            } catch (RuntimeException ignored) {
            }
        }
        if (powerSave == null) {
            try {
                PowerManager pm = appContext.getSystemService(PowerManager.class);
                if (pm != null) {
                    powerSave = pm.isPowerSaveMode();
                }
            } catch (RuntimeException ignored) {
            }
        }
        try {
            return buildBatteryJson(percent, charging, plugged, powerSave);
        } catch (JSONException ignored) {
            return null;
        }
    }

    private static JSONArray readVolumesJson(Context appContext) {
        try {
            var settings = new SystemDeviceReader(appContext).readDeviceSettings();
            if (settings == null || settings.getVolumes() == null) return null;
            JSONArray out = new JSONArray();
            for (var volume : settings.getVolumes()) {
                if (volume == null) continue;
                String mapped = mapVolumeStream(volume.getStream());
                if (mapped == null) continue;
                int pct = volumePercent(volume.getCurrent(), volume.getMax());
                if (pct < 0) continue;
                out.put(new JSONObject().put("stream", mapped).put("percent", pct));
            }
            return out.length() > 0 ? out : null;
        } catch (JSONException | RuntimeException ignored) {
            return null;
        }
    }

    private static String readAppearance(Context appContext) {
        try {
            String raw = BuildConfig.ALPHA_CORE_HEADLESS ? AlphaDisplayRequest.readTheme(appContext)
                : AlphaPreferencesProvider.readForCore(appContext, AlphaIpcContract.KEY_APPEARANCE);
            return mapAppearance(raw);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static JSONObject readAccountJson(Context appContext) {
        try {
            CredentialReader reader = DeviceCustody.reader(appContext, BuildConfig.CLOUD_API_ORIGIN);
            if (reader == null) return null;
            CredentialReader.Credential active = reader.current();
            boolean signedIn = active != null
                && active.account() != null
                && active.account().complete()
                && (active.keyExpiresAt() <= 0L || active.keyExpiresAt() > System.currentTimeMillis());
            JSONObject account = new JSONObject().put("signedIn", signedIn);
            if (signedIn) {
                String contact = readCachedContact(appContext);
                if (contact != null) {
                    account.put("contact", contact);
                }
            }
            return account;
        } catch (JSONException | RuntimeException ignored) {
            return null;
        }
    }

    private static String readCachedContact(Context appContext) {
        try {
            String email = AlphaPreferencesProvider.readForCore(appContext, PREF_ACCOUNT_EMAIL);
            if (email != null && !email.isBlank()) return email.trim();
            String contact = AlphaPreferencesProvider.readForCore(appContext, PREF_ACCOUNT_CONTACT);
            if (contact != null && !contact.isBlank()) return contact.trim();
        } catch (RuntimeException ignored) {
        }
        return null;
    }

    private static JSONObject readAppJson() {
        try {
            if (BuildConfig.VERSION_CODE <= 0) return null;
            JSONObject app = new JSONObject().put("build", BuildConfig.VERSION_CODE);
            if (BuildConfig.VERSION_NAME != null && !BuildConfig.VERSION_NAME.isBlank()) {
                app.put("version", BuildConfig.VERSION_NAME.trim());
            }
            return app;
        } catch (JSONException ignored) {
            return null;
        }
    }
}
