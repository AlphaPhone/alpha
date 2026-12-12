package ai.alphacompute.alphaphone;

import ai.alphacompute.ipc.AlphaIpcContract;

import android.app.Activity;
import android.app.role.RoleManager;
import android.os.Build;
import android.os.Looper;
import android.telecom.Call;
import android.telecom.VideoProfile;
import java.util.List;
import java.util.function.Function;

/** The open owner stage can respond only to the same Telecom ring. It cannot end a connected call. */
public final class AlphaRingResponse {
    private AlphaRingResponse() {}

    public static boolean respond(Activity host, Object requestId, Object answer, List<String> calls,
        Function<String, Call> lookup) {
        if (Looper.myLooper() != Looper.getMainLooper() || host == null || !(requestId instanceof String id)
            || id.isBlank() || id.length() > 64 || !(answer instanceof Boolean accept)) return false;
        try {
            RoleManager roles = host.getSystemService(RoleManager.class);
            if (roles == null || !roles.isRoleHeld(RoleManager.ROLE_DIALER) || !host.hasWindowFocus()
                || host.isFinishing() || host.isDestroyed() || !AlphaIpcContract.isInteractiveAndUnlocked(host)) return false;
            var observed = AlphaCallState.read(host);
            if (!Boolean.TRUE.equals(observed.inCall) || !Boolean.FALSE.equals(observed.emergency)) return false;
            Call selected = null;
            for (String key : calls) {
                Call call = lookup.apply(key);
                if (call == null || call.getDetails() == null ||
                    call.getDetails().hasProperty(Call.Details.PROPERTY_NETWORK_IDENTIFIED_EMERGENCY_CALL) ||
                    call.getDetails().hasProperty(Call.Details.PROPERTY_EMERGENCY_CALLBACK_MODE) ||
                    call.getDetails().hasProperty(Call.Details.PROPERTY_IS_EXTERNAL_CALL)) return false;
                if (!ringing(call)) continue;
                if (selected != null || !id.equals(key)) return false;
                selected = call;
            }
            if (selected == null || selected != lookup.apply(id) || !ringing(selected)) return false;
            if (accept) selected.answer(VideoProfile.STATE_AUDIO_ONLY);
            else selected.reject(false, null);
            return true;
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    private static boolean ringing(Call call) {
        int state = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ? call.getDetails().getState() : call.getState();
        return state == Call.STATE_RINGING ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && state == Call.STATE_SIMULATED_RINGING);
    }
}
