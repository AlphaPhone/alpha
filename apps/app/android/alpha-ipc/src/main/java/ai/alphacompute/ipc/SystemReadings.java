package ai.alphacompute.ipc;

import android.content.Context;
import android.location.LocationManager;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import org.json.JSONObject;

/** Isolate the complete Settings report from the two single facts used during setup. */
public final class SystemReadings {
    private static final BackgroundReading<JSONObject> REPORT = new BackgroundReading<>("settings-report");
    private static final BackgroundReading<JSONObject> WIFI = new BackgroundReading<>("wifi-active");
    private static final BackgroundReading<JSONObject> LOCATION = new BackgroundReading<>("location-enabled");

    private SystemReadings() {}

    public static CompletableFuture<JSONObject> read(
        Context context, String field, Function<Context, Map<String, Object>> report
    ) {
        Context app = context.getApplicationContext();
        return switch (field) {
            case "report" -> REPORT.request(() -> new JSONObject(report.apply(app)));
            case "wifiActive" -> WIFI.request(() -> {
                ConnectivityManager manager = app.getSystemService(ConnectivityManager.class);
                if (manager == null) return null;
                NetworkCapabilities active = manager.getNetworkCapabilities(manager.getActiveNetwork());
                return new JSONObject(Map.of(field, active != null && active.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)));
            });
            case "locationEnabled" -> LOCATION.request(() -> {
                LocationManager manager = app.getSystemService(LocationManager.class);
                return manager == null ? null : new JSONObject(Map.of(field, manager.isLocationEnabled()));
            });
            default -> CompletableFuture.completedFuture(null);
        };
    }
}
