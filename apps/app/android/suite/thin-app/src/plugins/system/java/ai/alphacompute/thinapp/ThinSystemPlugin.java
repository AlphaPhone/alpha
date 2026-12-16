package ai.alphacompute.thinapp;

import ai.alphacompute.ipc.SystemAudioControls;
import ai.alphacompute.ipc.SystemReadings;
import ai.eliza.plugins.system.SystemFacts;
import ai.eliza.plugins.system.SystemPlugin;
import ai.eliza.plugins.system.clock.ClockHandoff;
import android.Manifest;
import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.getcapacitor.annotation.Permission;
import java.util.ArrayList;
import org.json.JSONException;

/** Thin standalone {@code ElizaSystem} with Alpha's audio controls and clock handoff. */
@CapacitorPlugin(name = "ElizaSystem", permissions = @Permission(alias = "camera", strings = { Manifest.permission.CAMERA }))
public final class ThinSystemPlugin extends SystemPlugin {
    @PluginMethod
    public void readSystemFacts(PluginCall call) {
        SystemReadings.read(getContext(), call.getString("field", ""), SystemFacts::read).thenAccept(facts -> {
            try {
                if (facts == null) call.reject("System information is unavailable", "UNAVAILABLE");
                else call.resolve(JSObject.fromJSONObject(facts));
            } catch (JSONException invalid) {
                call.reject("System information is unavailable", "UNAVAILABLE");
            }
        });
    }

    /** An exported app window never doubles as the trusted assistant entry. */
    @Override protected boolean isAssistantLaunch(android.content.Intent intent) {
        return false;
    }

    @PluginMethod public void setStreamLevel(PluginCall call) {
        try {
            call.resolve(JSObject.fromJSONObject(SystemAudioControls.setVolume(getContext(), call.getData())));
        } catch (JSONException | RuntimeException failure) {
            call.reject("Android could not confirm the volume setting", "UNAVAILABLE");
        }
    }

    @PluginMethod public void setStreamMuted(PluginCall call) {
        try {
            call.resolve(JSObject.fromJSONObject(SystemAudioControls.setStreamMuted(getContext(), call.getData())));
        } catch (JSONException | RuntimeException failure) {
            call.reject("Android could not confirm the mute setting", "UNAVAILABLE");
        }
    }

    @PluginMethod public void openClock(PluginCall call) {
        String action = call.getString("action", "");
        JSArray days = call.getArray("days");
        ArrayList<Integer> repeats = null;
        if (days != null) {
            repeats = new ArrayList<>(days.length());
            for (int index = 0; index < days.length(); index++) {
                Object value = days.opt(index);
                if (!(value instanceof Integer day)) {
                    respond(call, ClockHandoff.result(action, ClockHandoff.Status.FAILED, "Choose valid repeat days"));
                    return;
                }
                repeats.add(day);
            }
        }
        final ArrayList<Integer> reviewedDays = repeats;
        if (getActivity() == null) {
            respond(call, ClockHandoff.result(action, ClockHandoff.Status.FAILED, "Open Alpha before continuing to Clock"));
            return;
        }
        getActivity().runOnUiThread(() -> respond(call, ClockHandoff.launch(
            getActivity(),
            "Alpha Phone",
            action,
            call.getInt("hour"),
            call.getInt("minute"),
            call.getString("label"),
            call.getInt("minutes"),
            call.getBoolean("reviewed", false),
            call.getString("timeZone"),
            reviewedDays
        )));
    }

    private void respond(PluginCall call, ClockHandoff.Result result) {
        JSObject reply = new JSObject()
            .put("action", result.action)
            .put("status", result.status.wire)
            .put("message", result.message);
        if (result.receiver != null) reply.put("receiver", result.receiver);
        call.resolve(reply);
    }
}
