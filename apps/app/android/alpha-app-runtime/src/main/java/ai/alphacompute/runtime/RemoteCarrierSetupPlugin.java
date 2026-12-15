package ai.alphacompute.runtime;

import ai.alphacompute.ipc.AlphaIpcContract;
import ai.alphacompute.ipc.IAlphaCarrierVisit;
import android.os.DeadObjectException;
import android.os.RemoteException;
import android.os.SystemClock;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

/** Core-proxied {@code AlphaCarrierSetup} plugin delegating carrier and eSIM setup queries to AlphaCore. */
@CapacitorPlugin(name = "AlphaCarrierSetup")
public final class RemoteCarrierSetupPlugin extends CorePluginProxy {
    @Override protected String corePluginName() { return "AlphaCarrierSetup"; }

    // spec/app/settings/carrier.md, "Opening the page reads nothing; leaving it, the phone locking or Alpha going to the background forgets everything it read, and an answer that comes later is refused"
    private void readPrivate(PluginCall call, boolean eidOnly) {
        if (!(getActivity() instanceof AlphaBaseActivity activity)) {
            call.reject("Open Carrier & SIM setup first.");
            return;
        }
        long visit = activity.carrierVisit();
        long expires = SystemClock.elapsedRealtime() + 10_000L;
        var gate = new IAlphaCarrierVisit.Stub() {
            @Override public boolean current() {
                return visit >= 0 && activity.carrierVisit() == visit && SystemClock.elapsedRealtime() < expires
                    && AlphaIpcContract.isInteractiveAndUnlocked(activity);
            }
        };
        if (!gate.current()) {
            call.reject("Open and unlock Carrier & SIM setup first.");
            return;
        }
        runOnWorker(call, () -> {
            var broker = connectBroker();
            try {
                if (broker == null || !gate.current()) throw new SecurityException();
                String raw = broker.readCarrierSetup(eidOnly, gate);
                activity.runOnUiThread(() -> {
                    if (gate.current()) resolveCoreReply(call, raw);
                    else call.reject("Carrier setup left the foreground.");
                });
            } catch (RemoteException | RuntimeException unavailable) {
                if (unavailable instanceof DeadObjectException) invalidateBroker(broker);
                call.reject("Carrier setup is unavailable.");
            }
        });
    }

    @PluginMethod public void read(PluginCall call) { readPrivate(call, false); }
    @PluginMethod public void readEid(PluginCall call) { readPrivate(call, true); }
    @PluginMethod public void openSettings(PluginCall call) { forwardToCore(call, "openSettings"); }
}
