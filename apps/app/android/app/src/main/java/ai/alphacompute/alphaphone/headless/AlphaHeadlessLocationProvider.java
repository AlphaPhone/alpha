package ai.alphacompute.alphaphone.headless;

import android.Manifest;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationManager;
import android.os.Build;
import androidx.core.content.ContextCompat;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Fail-closed location, timezone, and local day context provider for Headless Core.
 * Returns no location unless Android location permission is granted, the device is unlocked,
 * and a finite fix exists within {@link #MAX_FIX_AGE_MS}.
 */
public final class AlphaHeadlessLocationProvider {
    public static final long MAX_FIX_AGE_MS = 30L * 60L * 1000L;
    private static final AtomicBoolean READING = new AtomicBoolean();
    private static final Executor WORKER = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "alpha-turn-location");
        thread.setDaemon(true);
        return thread;
    });

    public record LocationFix(
        double latitude,
        double longitude,
        float accuracyMeters,
        long timestampMs,
        String source,
        boolean finePrecision
    ) {}

    public interface Environment {
        boolean hasFineLocationPermission();
        boolean hasCoarseLocationPermission();
        boolean isDeviceLocked();
        long nowMs();
        ZoneId timeZone();
        List<LocationFix> readKnownFixes();
    }

    private AlphaHeadlessLocationProvider() {}

    /** The optional fix for this turn only. A busy reader never queues another turn or shares its result. */
    public static CompletableFuture<LocationFix> request(Context context, boolean sensitive) {
        if (context == null || sensitive) return CompletableFuture.completedFuture(null);
        return request(new AndroidEnvironment(context.getApplicationContext()));
    }

    static CompletableFuture<LocationFix> request(Environment env) {
        if (!READING.compareAndSet(false, true)) return CompletableFuture.completedFuture(null);
        return CompletableFuture.supplyAsync(() -> {
            try {
                return readCurrentLocation(env);
            } catch (RuntimeException unavailable) {
                return null;
            } finally {
                READING.set(false);
            }
        }, WORKER);
    }

    static LocationFix readCurrentLocation(Environment env) {
        if (env == null) return null;
        if (env.isDeviceLocked()) return null;
        boolean hasFine = env.hasFineLocationPermission();
        boolean hasCoarse = env.hasCoarseLocationPermission();
        if (!hasFine && !hasCoarse) return null;

        List<LocationFix> fixes = env.readKnownFixes();
        if (fixes == null || fixes.isEmpty()) return null;
        if (env.isDeviceLocked() || hasFine != env.hasFineLocationPermission()
            || (!hasFine && !env.hasCoarseLocationPermission())) return null;
        long now = env.nowMs();

        LocationFix best = null;
        for (LocationFix candidate : fixes) {
            if (!isValidFreshFix(candidate, now)) continue;
            if (best == null || candidate.timestampMs() > best.timestampMs()) {
                best = candidate;
            }
        }
        if (best == null) return null;
        return new LocationFix(
            best.latitude(),
            best.longitude(),
            best.accuracyMeters(),
            best.timestampMs(),
            best.source(),
            hasFine && best.finePrecision()
        );
    }

    static JSONObject readLocationJson(Environment env) {
        return toLocationJson(readCurrentLocation(env));
    }

    public static JSONObject toLocationJson(LocationFix fix) {
        if (fix == null) return null;
        try {
            JSONObject obj = new JSONObject()
                .put("latitude", fix.latitude())
                .put("longitude", fix.longitude())
                .put("capturedAt", Instant.ofEpochMilli(fix.timestampMs()).toString())
                .put("source", normalizeSource(fix.source()))
                .put("precision", fix.finePrecision() ? "fine" : "coarse");
            if (Float.isFinite(fix.accuracyMeters()) && fix.accuracyMeters() >= 0f) {
                obj.put("accuracyMeters", Math.round(fix.accuracyMeters() * 10.0) / 10.0);
            }
            return obj;
        } catch (JSONException invalid) {
            return null;
        }
    }

    static JSONObject buildTurnContextMetadata(Environment env, boolean includeLocation) {
        JSONObject meta = new JSONObject();
        if (env == null) return meta;
        ZoneId zone = env.timeZone() != null ? env.timeZone() : ZoneId.systemDefault();
        long now = env.nowMs();
        LocalDate day = Instant.ofEpochMilli(now).atZone(zone).toLocalDate();
        try {
            meta.put("timezone", zone.getId());
            meta.put("day", day.toString());
            if (includeLocation) {
                JSONObject loc = readLocationJson(env);
                if (loc != null) {
                    meta.put("location", loc);
                }
            }
        } catch (JSONException ignored) {
        }
        return meta;
    }

    static boolean isValidFreshFix(LocationFix fix, long nowMs) {
        if (fix == null) return false;
        if (!Double.isFinite(fix.latitude()) || !Double.isFinite(fix.longitude())) return false;
        if (fix.latitude() < -90.0 || fix.latitude() > 90.0) return false;
        if (fix.longitude() < -180.0 || fix.longitude() > 180.0) return false;
        if (fix.timestampMs() <= 0L) return false;
        long age = nowMs - fix.timestampMs();
        return age >= -60_000L && age <= MAX_FIX_AGE_MS;
    }

    private static String normalizeSource(String raw) {
        if (raw == null || raw.isBlank()) return "network";
        return switch (raw.trim().toLowerCase(java.util.Locale.ROOT)) {
            case "gps" -> "gps";
            case "fused" -> "fused";
            case "passive" -> "passive";
            default -> "network";
        };
    }

    private static final class AndroidEnvironment implements Environment {
        private final Context appContext;

        AndroidEnvironment(Context appContext) {
            this.appContext = appContext;
        }

        @Override public boolean hasFineLocationPermission() {
            return ContextCompat.checkSelfPermission(appContext, Manifest.permission.ACCESS_FINE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
        }

        @Override public boolean hasCoarseLocationPermission() {
            return ContextCompat.checkSelfPermission(appContext, Manifest.permission.ACCESS_COARSE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
        }

        @Override public boolean isDeviceLocked() {
            KeyguardManager km = appContext.getSystemService(KeyguardManager.class);
            return km != null && (km.isKeyguardLocked() || km.isDeviceLocked());
        }

        @Override public long nowMs() {
            return System.currentTimeMillis();
        }

        @Override public ZoneId timeZone() {
            return ZoneId.systemDefault();
        }

        @Override public List<LocationFix> readKnownFixes() {
            LocationManager lm = appContext.getSystemService(LocationManager.class);
            if (lm == null) return List.of();
            boolean fine = hasFineLocationPermission();
            List<String> providers = new ArrayList<>();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                providers.add(LocationManager.FUSED_PROVIDER);
            }
            if (fine) {
                providers.add(LocationManager.GPS_PROVIDER);
            }
            providers.add(LocationManager.NETWORK_PROVIDER);
            providers.add(LocationManager.PASSIVE_PROVIDER);

            List<LocationFix> fixes = new ArrayList<>();
            for (String provider : providers) {
                try {
                    Location loc = lm.getLastKnownLocation(provider);
                    if (loc == null) continue;
                    boolean providerFine = fine && (LocationManager.GPS_PROVIDER.equals(provider)
                        || (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && LocationManager.FUSED_PROVIDER.equals(provider)));
                    fixes.add(new LocationFix(
                        loc.getLatitude(),
                        loc.getLongitude(),
                        loc.hasAccuracy() ? loc.getAccuracy() : -1f,
                        loc.getTime(),
                        provider,
                        providerFine
                    ));
                } catch (RuntimeException unavailable) {
                }
            }
            return fixes;
        }
    }
}
