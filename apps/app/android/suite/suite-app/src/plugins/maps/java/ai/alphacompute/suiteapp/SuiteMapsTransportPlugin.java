package ai.alphacompute.suiteapp;

import android.app.Activity;
import android.content.Intent;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

/** Standalone {@code AlphaMapsTransport} plugin managing background navigation sessions for Maps. */
@CapacitorPlugin(name = "AlphaMapsTransport")
public final class SuiteMapsTransportPlugin extends Plugin {
    private volatile boolean destroyed;

    private final SuiteNavigationService.StopListener navigationStops = (session, reason) -> {
        if (destroyed) return;
        notifyListeners("navigationStopped", new JSObject().put("sessionId", session).put("reason", reason));
    };

    private static String boundedText(PluginCall call, String name) {
        String value = call.getString(name, "");
        return value == null ? "" : value.length() > 200 ? value.substring(0, 200) : value;
    }

    @Override public void load() {
        super.load();
        if (getActivity() != null) {
            SuiteNavigationService.offerFromIntent(getActivity().getIntent());
        }
    }

    @Override protected void handleOnNewIntent(Intent intent) {
        boolean open = SuiteNavigationService.offerFromIntent(intent);
        super.handleOnNewIntent(intent);
        if (open && getBridge() != null) getBridge().triggerWindowJSEvent("alpha:maps-open");
    }

    private boolean canReadOpen() {
        Activity activity = getActivity();
        return !destroyed && activity != null && !activity.isFinishing() && !activity.isDestroyed();
    }

    @PluginMethod public void consumeNavigationOpen(PluginCall call) {
        String session = canReadOpen()
            ? SuiteNavigationService.consumeShowMaps(navigationStops) : null;
        JSObject result = new JSObject().put("open", session != null);
        if (session != null) result.put("sessionId", session);
        call.resolve(result);
    }

    @PluginMethod public void clearNavigationOpen(PluginCall call) {
        if (canReadOpen()) SuiteNavigationService.clearShowMaps(navigationStops);
        call.resolve();
    }

    @PluginMethod public void navigationAvailability(PluginCall call) {
        call.resolve(new JSObject()
            .put("background", SuiteNavigationService.declared(getContext()))
            .put("activeSessionId", SuiteNavigationService.activeSession()));
    }

    @PluginMethod public void startNavigation(PluginCall call) {
        String session = call.getString("sessionId");
        if (session == null || !session.matches(SuiteNavigationService.SESSION_PATTERN)) {
            call.reject("Invalid navigation session");
            return;
        }
        if (!SuiteNavigationService.declared(getContext())) {
            call.reject("Background navigation is unavailable in this build", "unavailable");
            return;
        }
        if (!SuiteNavigationService.locationGranted(getContext())) {
            call.reject("Location permission is required for background navigation", "permission-denied");
            return;
        }
        if (destroyed) {
            call.reject("Background navigation is unavailable: Alpha closed", "unavailable");
            return;
        }
        try {
            Activity activity = getActivity();
            boolean started = SuiteNavigationService.start(
                getContext(),
                session,
                boundedText(call, "title"),
                boundedText(call, "text"),
                navigationStops,
                activity == null ? null : activity.getComponentName(),
                () -> !destroyed
            );
            if (!started) {
                call.reject(
                    destroyed ? "Background navigation is unavailable: Alpha closed" : "Background navigation changed",
                    "unavailable"
                );
                return;
            }
            call.resolve();
        } catch (RuntimeException refused) {
            call.reject("Background navigation could not start", "unavailable");
        }
    }

    @PluginMethod public void updateNavigation(PluginCall call) {
        String session = call.getString("sessionId");
        boolean active;
        try {
            active = session != null && SuiteNavigationService.update(
                getContext(),
                session,
                boundedText(call, "title"),
                boundedText(call, "text"),
                navigationStops
            );
        } catch (RuntimeException unavailable) {
            active = false;
        }
        call.resolve(new JSObject().put("active", active));
    }

    @PluginMethod public void navigationArrived(PluginCall call) {
        boolean shown;
        try {
            shown = !destroyed && SuiteNavigationService.arrived(
                getContext(),
                navigationStops,
                boundedText(call, "title"),
                boundedText(call, "text")
            );
        } catch (RuntimeException unavailable) {
            shown = false;
        }
        call.resolve(new JSObject().put("shown", shown));
    }

    @PluginMethod public void stopNavigation(PluginCall call) {
        String session = call.getString("sessionId");
        boolean stopped = session != null && SuiteNavigationService.stop(getContext(), session, navigationStops, "app");
        call.resolve(new JSObject().put("stopped", stopped));
    }

    @Override protected void handleOnDestroy() {
        destroyed = true;
        SuiteNavigationService.stop(getContext(), null, navigationStops, "renderer-closed");
        super.handleOnDestroy();
    }
}
