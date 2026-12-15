package ai.alphacompute.runtime;

import ai.alphacompute.ipc.AlphaIpcContract;
import ai.alphacompute.ipc.IAlphaWorkflowNoticeVisit;
import android.content.Intent;
import android.os.DeadObjectException;
import com.getcapacitor.JSObject;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import org.json.JSONObject;

/** Core-proxied {@code ElizaNotifications} Capacitor plugin delegating notification mirroring and workflow notices to AlphaCore. */
@CapacitorPlugin(name = "ElizaNotifications")
public final class RemoteNotificationsPlugin extends CorePluginProxy {
    @Override protected String corePluginName() { return "ElizaNotifications"; }

    private volatile long workflowEpoch;

    void workflowFocused() {
        notifyListeners("pendingWorkflowTap", new JSObject(), true);
    }

    // spec/app/workflows/approvals.md, "A tap reads the approval it names again from the agent, whatever the phone believed"
    private void workflow(PluginCall call, String method) {
        if (!(getActivity() instanceof AlphaBaseActivity activity)) {
            call.reject("Workflows is unavailable");
            return;
        }
        long visit = activity.workflowVisit();
        if (visit < 0) {
            call.reject("Workflows must be in front");
            return;
        }
        long epoch = workflowEpoch;
        var gate = new IAlphaWorkflowNoticeVisit.Stub() {
            @Override public boolean current() {
                return activity.workflowVisit() == visit && AlphaIpcContract.isInteractiveAndUnlocked(activity);
            }
        };
        Intent launch = "pendingWorkflowTap".equals(method) ? activity.getIntent() : null;
        String action = launch == null ? null : launch.getAction();
        String data = launch == null ? null : launch.getDataString();
        boolean capture = launch != null && (launch.getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) == 0
            && (AlphaIpcContract.WORKFLOW_NOTICE_OPEN.equals(action) || AlphaIpcContract.WORKFLOW_NOTICE_ASK.equals(action))
            && data != null && data.startsWith(AlphaIpcContract.WORKFLOW_NOTICE_PREFIX);
        runOnWorker(call, () -> {
            var broker = connectBroker();
            try {
                if (broker == null || !gate.current()) throw new SecurityException();
                JSONObject input = "pendingWorkflowTap".equals(method) ? new JSONObject() : call.getData();
                if (capture) input.put("action", action).put("data", data);
                String raw = broker.workflowNoticeCall(method, input.toString(), epoch, gate);
                JSONObject reply = new JSONObject(raw);
                if (!gate.current()) throw new SecurityException();
                if (reply.optBoolean("ok")) {
                    if ("workflowApprovalScope".equals(method)) workflowEpoch = reply.getJSONObject("result").optLong("epoch", 0);
                    if (capture) activity.runOnUiThread(() -> {
                        if (activity.getIntent() == launch && data.equals(launch.getDataString())) launch.setData(null);
                    });
                }
                resolveCoreReply(call, raw);
            } catch (Exception unavailable) {
                if (unavailable instanceof DeadObjectException) invalidateBroker(broker);
                call.reject("Workflow notices are unavailable");
            }
        });
    }

    @PluginMethod public void status(PluginCall call) { forwardToCore(call, "status"); }
    @PluginMethod public void dismiss(PluginCall call) { forwardToCore(call, "dismiss"); }
    @PluginMethod public void clear(PluginCall call) { forwardToCore(call, "clear"); }
    @PluginMethod public void open(PluginCall call) { forwardToCore(call, "open"); }
    @PluginMethod public void openChannelSettings(PluginCall call) { forwardToCore(call, "openChannelSettings"); }
    @PluginMethod public void openNotificationAccess(PluginCall call) { forwardToCore(call, "openNotificationAccess"); }
    @PluginMethod public void crossAppStatus(PluginCall call) { forwardToCore(call, "crossAppStatus"); }
    @PluginMethod public void resumeCrossApp(PluginCall call) { forwardToCore(call, "resumeCrossApp"); }
    @PluginMethod public void notificationApps(PluginCall call) { forwardToCore(call, "notificationApps"); }
    @PluginMethod public void notificationHistory(PluginCall call) { forwardToCore(call, "notificationHistory"); }
    @PluginMethod public void clearNotificationHistory(PluginCall call) { forwardToCore(call, "clearNotificationHistory"); }
    @PluginMethod public void setNotificationPolicy(PluginCall call) { forwardToCore(call, "setNotificationPolicy"); }
    @PluginMethod public void noticeOwner(PluginCall call) { workflow(call, "noticeOwner"); }
    @PluginMethod public void workflowPresentationCapabilities(PluginCall call) { workflow(call, "workflowPresentationCapabilities"); }
    @PluginMethod public void workflowApprovalScope(PluginCall call) { workflow(call, "workflowApprovalScope"); }
    @PluginMethod public void postWorkflow(PluginCall call) { workflow(call, "postWorkflow"); }
    @PluginMethod public void postWorkflowApproval(PluginCall call) { workflow(call, "postWorkflowApproval"); }
    @PluginMethod public void withdrawWorkflowApproval(PluginCall call) { workflow(call, "withdrawWorkflowApproval"); }
    @PluginMethod public void resumeWorkflowApproval(PluginCall call) { workflow(call, "resumeWorkflowApproval"); }
    @PluginMethod public void pendingWorkflowTap(PluginCall call) { workflow(call, "pendingWorkflowTap"); }
    @PluginMethod public void consumeWorkflowTap(PluginCall call) { workflow(call, "consumeWorkflowTap"); }
    @PluginMethod public void workflowReceipt(PluginCall call) { workflow(call, "workflowReceipt"); }
}
