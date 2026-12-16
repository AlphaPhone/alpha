// spec/agent/index.md, "Story: Run Alpha's agent on the phone"
package ai.alphacompute.alphaphone;

import ai.alphacompute.alphaphone.AlphaAgentService.LauncherLifecycle;
import ai.alphacompute.alphaphone.overlay.AlphaControlUpgrade;
import ai.alphacompute.alphaphone.overlay.AlphaLauncherDriveReview;
import ai.eliza.os.agent.AgentChannel;
import ai.eliza.os.agent.AgentPlugin;
import ai.eliza.os.agent.AgentService;
import ai.eliza.os.agent.ChannelPolicy.FailCode;
import ai.eliza.os.agent.ChannelPolicy.Outcome;
import android.app.Activity;
import android.content.Context;
import com.getcapacitor.JSObject;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.function.Supplier;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * AlphaCore {@code ElizaAgent} plugin routing lifecycle commands and status observations through
 * {@link AlphaAgentService} so zero-cloud local mode and Cloud mode share one resident channel.
 */
@CapacitorPlugin(name = "ElizaAgent")
public final class AlphaAgentPlugin extends AgentPlugin {
  private final LauncherLifecycle lifecycle = new LauncherLifecycle();
  private final String driveStreamOwner = "launcher-drive-" + UUID.randomUUID();
  private final AlphaLauncherDriveReview driveReviews = new AlphaLauncherDriveReview();
  private final ConcurrentHashMap<String, ActiveDriveTurn> activeDriveTurns = new ConcurrentHashMap<>();
  private final AtomicBoolean destroyed = new AtomicBoolean(false);
  private final Supplier<Context> contextOverride;
  private final Supplier<Activity> activityOverride;
  private final BiConsumer<String, JSObject> eventOverride;
  private AutoCloseable combinedObservation;

  public AlphaAgentPlugin() {
    this(null, null, null);
  }

  AlphaAgentPlugin(Supplier<Context> contextOverride, Supplier<Activity> activityOverride, BiConsumer<String, JSObject> eventOverride) {
    this.contextOverride = contextOverride;
    this.activityOverride = activityOverride;
    this.eventOverride = eventOverride;
  }

  private record ActiveDriveTurn(AlphaLauncherDriveReview.PreparedStreamTurn turn, AtomicBoolean active) implements AutoCloseable {
    @Override public void close() {
      active.set(false);
      turn.close();
    }
  }

  @Override public void load() {
    combinedObservation = AlphaAgentService.observe(() -> emit("status", combinedStatus()));
  }

  @Override @PluginMethod public void getStatus(PluginCall call) {
    call.resolve(combinedStatus());
  }

  @Override @PluginMethod public void start(PluginCall call) {
    runLifecycle(call, () -> lifecycle.start(pluginContext(), LauncherLifecycle.request(
        Boolean.TRUE.equals(call.getData().opt("resident")), Boolean.TRUE.equals(call.getData().opt("explicit")))));
  }

  @Override @PluginMethod public void stop(PluginCall call) {
    runLifecycle(call, () -> lifecycle.stop(pluginContext(), call.getData()));
  }

  // spec/app/account/index.md, "Story: Reopen Alpha"
  @PluginMethod public void checkStop(PluginCall call) {
    JSObject result = new JSObject();
    result.put("purpose", lifecycle.checkStop(pluginContext(), call.getData()));
    call.resolve(result);
  }

  @Override @PluginMethod public void restart(PluginCall call) {
    runLifecycle(call, () -> lifecycle.start(pluginContext(), LauncherLifecycle.Start.RESTART));
  }

  // spec/app/account/records.md, "Story: Restart after a failure that kept records"
  @Override @PluginMethod public void reviewRecovery(PluginCall call) {
    call.resolve(answer(AlphaRecordsRecovery.reviewForApp(pluginContext())));
  }

  @Override @PluginMethod public void archiveRecovery(PluginCall call) {
    call.resolve(answer(AlphaRecordsRecovery.archiveForApp(call.getString("reviewToken", ""))));
  }

  @Override @PluginMethod public void request(PluginCall call) {
    submit(call, false);
  }

  @Override @PluginMethod public void requestStream(PluginCall call) {
    submit(call, true);
  }

  @Override @PluginMethod public void abort(PluginCall call) {
    String id = call.getString("id", "");
    ActiveDriveTurn active = activeDriveTurns.remove(id);
    if (active != null) {
      active.close();
      call.resolve(new JSObject().put("aborted", AgentService.channel().abort(driveStreamOwner, id)));
      return;
    }
    super.abort(call);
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
      if (!streamed && AlphaLauncherDriveReview.isConversationsCollectionRoute(method, path)) {
        long epoch = AgentService.channel().policy().servingEpoch();
        super.request(observeConversationRooms(call, epoch));
        return;
      }
      send.run();
      return;
    }
    var channel = AgentService.channel();
    var policy = channel.policy();
    long epoch = policy.servingEpoch();
    boolean verified = AlphaAgentService.verifyInference(epoch, method, path);
    if (!verified) {
      call.reject("NotReady", "NotReady");
      return;
    }
    if (streamed && AlphaHeadlessViewOpenHandler.isConversationTurnRequest(method, path)) {
      submitConversationStream(call, channel, epoch, method, path);
      return;
    }
    if (!streamed && AlphaHeadlessViewOpenHandler.isConversationTurnRequest(method, path)) {
      stripSpoofedDriveReviewTurn(call);
    }
    if (!AlphaAgentService.dispatchChecked(policy, epoch, method, path, false, () -> {
      send.run();
      return true;
    })) call.reject("NotReady", "NotReady");
  }

  private void submitConversationStream(PluginCall call, AgentChannel channel, long epoch, String method, String path) {
    String id = call.getString("id", "");
    byte[] rawBody = encodeBody(call);
    Map<String, Object> headers = extractHeaders(call);
    AtomicBoolean turnActive = new AtomicBoolean(true);
    AlphaLauncherDriveReview.PreparedStreamTurn prepared = driveReviews.prepareStreamingTurn(
        pluginContext(), this::pluginActivity, channel, epoch, method, path, rawBody,
        () -> turnActive.get() && !destroyed.get());
    ActiveDriveTurn activeTurn = new ActiveDriveTurn(prepared, turnActive);
    AgentChannel.Listener listener = new AgentChannel.Listener() {
      @Override public void head(String callId, long index, int status, Map<String, String> responseHeaders) {
        JSObject head = streamFrame(callId, "head", index);
        head.put("status", status);
        JSObject named = new JSObject();
        responseHeaders.forEach(named::put);
        head.put("headers", named);
        emit("streamData", head);
      }

      @Override public void chunk(String callId, long index, byte[] data) {
        prepared.onSseChunk(data);
        JSObject chunk = streamFrame(callId, "chunk", index);
        chunk.put("dataBase64", Base64.getEncoder().encodeToString(data));
        emit("streamData", chunk);
      }

      @Override public void event(String callId, long index, JSONObject event) {}

      @Override public void settled(String callId, Outcome outcome, byte[] body) {
        activeDriveTurns.remove(id, activeTurn);
        activeTurn.close();
        emit("streamEnd", streamEnding(callId, outcome));
      }
    };
    if (activeDriveTurns.putIfAbsent(id, activeTurn) != null) {
      activeTurn.close();
      call.reject("IdInUse", "IdInUse");
      return;
    }
    FailCode refused = AlphaAgentService.dispatchChecked(channel.policy(), epoch, method, path, FailCode.NOT_READY,
        listener, watched -> channel.ask(driveStreamOwner, id, method, path, true, prepared.body(), headers, watched));
    if (refused != null) {
      activeDriveTurns.remove(id, activeTurn);
      activeTurn.close();
      String code = failCodeName(refused);
      call.reject(code, code);
      return;
    }
    call.resolve(new JSObject().put("id", id));
  }

  private PluginCall observeConversationRooms(PluginCall call, long epoch) {
    return new PluginCall(null, call.getPluginId(), call.getCallbackId(), call.getMethodName(), call.getData()) {
      @Override public void resolve(JSObject ret) {
        if (ret != null) {
          int status = ret.optInt("status", 0);
          if (status >= 200 && status < 300 && epoch > 0L
              && AgentService.channel().policy().servingEpoch() == epoch) {
            driveReviews.recordConversationRooms(epoch, ret.opt("data"));
          }
        }
        call.resolve(ret);
      }

      @Override public void resolve() {
        call.resolve();
      }

      @Override public void reject(String msg, String code, Exception ex, JSObject data) {
        call.reject(msg, code, ex, data);
      }
    };
  }

  private static void stripSpoofedDriveReviewTurn(PluginCall call) {
    Object raw = call.getData().opt("body");
    if (raw instanceof JSONObject obj) {
      JSONObject meta = obj.optJSONObject("metadata");
      if (meta != null) meta.remove("driveReviewTurn");
    }
  }

  private static byte[] encodeBody(PluginCall call) {
    Object body = call.getData().opt("body");
    String text = body == null || body == JSONObject.NULL ? null
        : body instanceof String plain ? JSONObject.quote(plain) : body.toString();
    return text == null ? null : text.getBytes(StandardCharsets.UTF_8);
  }

  private static Map<String, Object> extractHeaders(PluginCall call) {
    Map<String, Object> named = new LinkedHashMap<>();
    Object given = call.getData().opt("headers");
    if (given == null || given == JSONObject.NULL) return named;
    if (!(given instanceof JSONObject headers)) {
      named.put("headers", given);
      return named;
    }
    for (var keys = headers.keys(); keys.hasNext();) {
      String key = keys.next();
      named.put(key, headers.opt(key));
    }
    return named;
  }

  private static JSObject streamFrame(String id, String kind, long index) {
    return new JSObject().put("id", id).put("kind", kind).put("index", index);
  }

  private static JSObject streamEnding(String id, Outcome outcome) {
    JSObject end = new JSObject().put("id", id);
    return switch (outcome.kind()) {
      case FAILED -> end.put("kind", "failed").put("code", failCodeName(outcome.code()));
      case ERROR -> end.put("kind", "error");
      case ABORTED -> end.put("kind", "aborted");
      case END, RESPONSE -> end.put("kind", "end");
    };
  }

  private static String failCodeName(FailCode code) {
    return switch (code) {
      case NOT_READY -> "NotReady";
      case ROUTE_REFUSED -> "RouteRefused";
      case TOO_LARGE -> "TooLarge";
      case ID_IN_USE -> "IdInUse";
      case TOPIC_IN_USE -> "TopicInUse";
      case BUSY -> "Busy";
      case RESTARTED -> "Restarted";
      case BROKEN -> "Broken";
    };
  }

  @Override protected void handleOnDestroy() {
    destroyed.set(true);
    for (ActiveDriveTurn turn : activeDriveTurns.values()) turn.close();
    activeDriveTurns.clear();
    AgentService.channel().abandon(driveStreamOwner);
    driveReviews.clear();
    lifecycle.close();
    if (combinedObservation != null) {
      try {
        combinedObservation.close();
      } catch (Exception ignored) {
      }
      combinedObservation = null;
    }
    super.handleOnDestroy();
  }

  private Context pluginContext() {
    return contextOverride != null ? contextOverride.get() : getContext();
  }

  private Activity pluginActivity() {
    return activityOverride != null ? activityOverride.get() : getActivity();
  }

  private void emit(String eventName, JSObject payload) {
    if (eventOverride != null) eventOverride.accept(eventName, payload);
    else notifyListeners(eventName, payload);
  }

  private JSObject combinedStatus() {
    return answer(AlphaAgentService.status(pluginContext()));
  }

  private static JSObject answer(JSONObject value) {
    try {
      return JSObject.fromJSONObject(value);
    } catch (JSONException impossible) {
      throw new IllegalStateException(impossible);
    }
  }

  private void runLifecycle(PluginCall call, java.util.function.BooleanSupplier action) {
    try {
      if (!action.getAsBoolean()) {
        call.resolve(JSObject.fromJSONObject(LauncherLifecycle.refused()));
        return;
      }
    } catch (JSONException impossible) {
      throw new IllegalStateException(impossible);
    } catch (IllegalStateException refused) {
      call.reject(refused.getMessage());
      return;
    }
    call.resolve(combinedStatus());
  }
}
