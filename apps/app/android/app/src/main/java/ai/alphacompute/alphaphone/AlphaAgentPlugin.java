// spec/agent/index.md, "Story: Run Alpha's agent on the phone"
package ai.alphacompute.alphaphone;

import ai.alphacompute.alphaphone.overlay.AlphaControlUpgrade;
import ai.eliza.os.agent.AgentPlugin;
import ai.eliza.os.agent.AgentService;
import com.getcapacitor.JSObject;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import org.json.JSONException;

/**
 * AlphaCore {@code ElizaAgent} plugin routing lifecycle commands and status observations through
 * {@link AlphaAgentService} so zero-cloud local mode and Cloud mode share one resident channel.
 */
@CapacitorPlugin(name = "ElizaAgent")
public final class AlphaAgentPlugin extends AgentPlugin {
  private AutoCloseable combinedObservation;

  @Override public void load() {
    combinedObservation = AlphaAgentService.observe(() -> notifyListeners("status", combinedStatus()));
  }

  @Override @PluginMethod public void getStatus(PluginCall call) {
    call.resolve(combinedStatus());
  }

  @Override @PluginMethod public void start(PluginCall call) {
    runLifecycle(call, () -> AlphaAgentService.startAgent(getContext()));
  }

  @Override @PluginMethod public void stop(PluginCall call) {
    runLifecycle(call, () -> AlphaAgentService.stopAgent(getContext()));
  }

  @Override @PluginMethod public void restart(PluginCall call) {
    runLifecycle(call, () -> AlphaAgentService.restartAgent(getContext()));
  }

  @Override @PluginMethod public void request(PluginCall call) {
    submit(call, false);
  }

  @Override @PluginMethod public void requestStream(PluginCall call) {
    submit(call, true);
  }

  private void submit(PluginCall call, boolean streamed) {
    if (AlphaControlUpgrade.reserved(call.getData())) {
      call.reject("RouteRefused", "RouteRefused");
      return;
    }
    Runnable send = () -> {
      if (streamed) super.requestStream(call);
      else super.request(call);
    };
    String method = call.getString("method", "");
    String path = call.getString("path", "");
    if (!AlphaAgentService.isInferenceTurn(method, path)) {
      send.run();
      return;
    }
    var policy = AgentService.channel().policy();
    long epoch = policy.servingEpoch();
    boolean verified = AlphaAgentService.verifyInference(epoch, method, path);
    if (!verified || !AlphaAgentService.dispatchChecked(policy, epoch, method, path, false, () -> {
      send.run();
      return true;
    })) call.reject("NotReady", "NotReady");
  }

  @Override protected void handleOnDestroy() {
    if (combinedObservation != null) {
      try {
        combinedObservation.close();
      } catch (Exception ignored) {
      }
      combinedObservation = null;
    }
    super.handleOnDestroy();
  }

  private JSObject combinedStatus() {
    try {
      return JSObject.fromJSONObject(AlphaAgentService.status(getContext()));
    } catch (JSONException impossible) {
      throw new IllegalStateException(impossible);
    }
  }

  private void runLifecycle(PluginCall call, Runnable action) {
    try {
      action.run();
    } catch (IllegalStateException refused) {
      call.reject(refused.getMessage());
      return;
    }
    call.resolve(combinedStatus());
  }
}
