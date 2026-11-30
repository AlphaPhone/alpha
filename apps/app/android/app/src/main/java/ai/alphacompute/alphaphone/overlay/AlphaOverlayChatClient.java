package ai.alphacompute.alphaphone.overlay;

import ai.alphacompute.alphaphone.AlphaAgentService;
import ai.alphacompute.alphaphone.AlphaCoreSpeechHost;
import ai.alphacompute.alphaphone.ipc.AlphaPreferencesProvider;
import ai.alphacompute.control.AlphaAccessibilityService;
import ai.alphacompute.control.AlphaControlBridgeClient;
import ai.alphacompute.control.AlphaControlPolicy;
import ai.alphacompute.ipc.AlphaIpcContract;
import ai.alphacompute.localllm.AlphaLocalInferenceHost;
import ai.eliza.os.agent.AgentChannel;
import ai.eliza.os.agent.AgentService;
import ai.eliza.os.agent.ChannelPolicy.CallerKind;
import ai.eliza.os.agent.ChannelPolicy.Outcome;
import ai.eliza.os.agent.ChannelPolicy.OutcomeKind;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.util.Log;
import android.view.Display;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * In-process chat, voice, screen-context, and device-control client for the native floating Ask Alpha UI.
 * Routes turns directly over {@link AgentService#channel()} (serving both local Gemma 4 and Cloud LLM),
 * reuses headless {@link AlphaCoreSpeechHost} honoring independent {@code alpha.voiceMode}, and attaches
 * policy-gated screen context and optional {@code mmproj} vision descriptions.
 */
public final class AlphaOverlayChatClient implements AutoCloseable {
    private static final String TAG = "AlphaOverlayChat";
    private static final String KEY_VOICE_MODE = "alpha.voiceMode";
    private static final long CONTROL_TIMEOUT_MS = 10_000L;
    private static final long CHAT_TIMEOUT_MS = 180_000L;
    private static final int MAX_CONTEXT_NODES = 24;
    private static final int MAX_CONTROL_OPS = 12;
    private static final long DEFAULT_LEASE_MS = 180_000L;

    /** Callback receiving streamed assistant replies, voice transcripts, and control state updates. */
    public interface Listener {
        void onAssistantDelta(String accumulatedText);
        void onAssistantDone(String finalText, boolean spoken);
        void onAssistantError(String message);
        void onVoiceState(boolean listening, String statusText);
        void onVoiceTranscript(String transcript);
        void onLeaseRequested(String packageName, String appLabel);
        void onControlState(boolean active, String packageName, String label, int usedOps, int maxOps);
    }

    /** Policy-gated screen context captured before expanding the Ask Alpha sheet. */
    public static final class ScreenSnapshot {
        public final String packageName;
        public final String appLabel;
        public final String webUri;
        public final boolean protectedScreen;
        public final boolean blockedTarget;
        public final String summary;
        public final int readableNodes;

        ScreenSnapshot(
            String packageName,
            String appLabel,
            String webUri,
            boolean protectedScreen,
            boolean blockedTarget,
            String summary,
            int readableNodes
        ) {
            this.packageName = packageName;
            this.appLabel = appLabel;
            this.webUri = webUri;
            this.protectedScreen = protectedScreen;
            this.blockedTarget = blockedTarget;
            this.summary = summary;
            this.readableNodes = readableNodes;
        }

        public boolean canShare() {
            return !protectedScreen && !blockedTarget && !packageName.isEmpty();
        }
    }

    private final Context appContext;
    private final Listener listener;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "AlphaOverlayChatWorker");
        thread.setDaemon(true);
        return thread;
    });
    private final AlphaControlBridgeClient bridgeClient;
    private final AtomicReference<AgentChannel.Call> activeCall = new AtomicReference<>();
    private final AtomicBoolean listening = new AtomicBoolean(false);
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final Object speechLock = new Object();

    private AlphaCoreSpeechHost speechHost;
    private volatile String conversationId = "";
    private volatile String activeRecordingId = "";
    private volatile String activeVoicePlugin = "AlphaVoiceCloud";

    public AlphaOverlayChatClient(Context context, Listener listener) {
        this.appContext = context.getApplicationContext();
        this.listener = listener;
        this.bridgeClient = new AlphaControlBridgeClient(this.appContext);
    }

    /** Captures a policy-gated snapshot of the underlying application before sheet expansion. */
    public ScreenSnapshot captureUnderlyingScreen() {
        AlphaAccessibilityService service = AlphaAccessibilityService.live();
        if (service == null) {
            return new ScreenSnapshot("", "", null, false, false, "", 0);
        }
        AlphaAccessibilityService.CapturedObservation obs = service.captureObservation(false, 40);
        if (obs == null) {
            return new ScreenSnapshot("", "", null, false, false, "", 0);
        }
        String pkg = obs.packageName == null ? "" : obs.packageName.trim();
        boolean protectedScreen = obs.protection != AlphaControlPolicy.ScreenProtection.ScreenClear;
        boolean blocked = pkg.isEmpty() || AlphaControlPolicy.isBlockedTarget(pkg, obs.activityName);
        String label = resolveAppLabel(pkg);
        if (protectedScreen || blocked) {
            return new ScreenSnapshot(pkg, label, null, protectedScreen, blocked, "", 0);
        }
        StringBuilder summary = new StringBuilder();
        summary.append("App: ").append(label).append(" (").append(pkg).append(")");
        if (obs.webUri != null && !obs.webUri.isBlank()) {
            summary.append("\nURL: ").append(obs.webUri.trim());
        }
        int readable = 0;
        List<AlphaAccessibilityService.SerializedNode> nodes = obs.nodes;
        if (nodes != null && !nodes.isEmpty()) {
            StringBuilder items = new StringBuilder();
            for (AlphaAccessibilityService.SerializedNode node : nodes) {
                if (node == null || node.sensitive) continue;
                String text = firstNonBlank(node.text, node.contentDescription, node.hintText);
                if (text.isEmpty()) continue;
                if (readable > 0) items.append(" | ");
                items.append(truncate(text, 64));
                readable++;
                if (readable >= MAX_CONTEXT_NODES) break;
            }
            if (readable > 0) {
                summary.append("\nVisible on screen: ").append(items);
            }
        }
        return new ScreenSnapshot(pkg, label, obs.webUri, false, false, summary.toString(), readable);
    }

    /** Sends a prompt over the resident agent UDS stream, optionally enriching with screen context and vision. */
    public void sendPrompt(String rawPrompt, ScreenSnapshot screen, boolean seeScreen, boolean speakReply) {
        if (closed.get()) return;
        String prompt = rawPrompt == null ? "" : rawPrompt.trim();
        if (prompt.isEmpty()) return;
        cancelActiveTurn();
        worker.execute(() -> runTurn(prompt, screen, seeScreen, speakReply));
    }

    /** Cancels any in-flight assistant stream. */
    public void cancelActiveTurn() {
        AgentChannel.Call current = activeCall.getAndSet(null);
        if (current != null) {
            try {
                current.close();
            } catch (RuntimeException ignored) {
            }
        }
    }

    /** Toggles push-to-talk voice dictation through headless {@link AlphaCoreSpeechHost}. */
    public void toggleVoiceInput() {
        if (closed.get()) return;
        if (listening.get()) {
            stopVoiceCapture();
        } else {
            startVoiceCapture();
        }
    }

    /** Grants an owner-approved device-control lease for {@code packageName}. */
    public void approveControlLease(String packageName) {
        if (closed.get() || packageName == null || packageName.isBlank()) return;
        worker.execute(() -> {
            try {
                JSONObject body = new JSONObject()
                    .put("packageName", packageName.trim())
                    .put("maxOps", MAX_CONTROL_OPS)
                    .put("durationMs", DEFAULT_LEASE_MS);
                AgentService.channel()
                    .request(CallerKind.RENDERER, "POST", "/api/alpha/control/lease", body.toString().getBytes(StandardCharsets.UTF_8))
                    .get(CONTROL_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                refreshControlState();
            } catch (Exception failed) {
                Log.w(TAG, "Lease approval failed: " + failed.getMessage());
            }
        });
    }

    /** Immediately halts any active device-control lease and pending operation. */
    public void cancelControl() {
        if (closed.get()) return;
        worker.execute(() -> {
            try {
                byte[] body = new JSONObject().put("reason", "kill_switch").toString().getBytes(StandardCharsets.UTF_8);
                AgentService.channel()
                    .request(CallerKind.RENDERER, "POST", "/api/alpha/control/stop", body)
                    .get(CONTROL_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                AgentService.request("POST", "/api/alpha-control/interrupt", body)
                    .get(CONTROL_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            } catch (Exception failed) {
                Log.w(TAG, "Control cancel failed: " + failed.getMessage());
            } finally {
                listener.onControlState(false, "", "", 0, 0);
            }
        });
    }

    /** Polls the resident agent's current device-control lease and pending operation state. */
    public void refreshControlState() {
        if (closed.get()) return;
        worker.execute(() -> {
            try {
                AgentChannel.Response response = AgentService.channel()
                    .request(CallerKind.RENDERER, "GET", "/api/alpha/control/state", null)
                    .get(CONTROL_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                if (response == null || response.status() != 200 || response.body() == null) return;
                JSONObject state = new JSONObject(new String(response.body(), StandardCharsets.UTF_8));
                JSONObject lease = state.optJSONObject("lease");
                if (lease == null) {
                    listener.onControlState(false, "", "", 0, 0);
                    return;
                }
                boolean active = "LeaseActive".equals(lease.optString("status", ""));
                String pkg = lease.optString("packageName", "");
                int usedOps = lease.optInt("usedOps", 0);
                int maxOps = lease.optInt("maxOps", MAX_CONTROL_OPS);
                listener.onControlState(active, pkg, resolveAppLabel(pkg), usedOps, maxOps);
            } catch (Exception ignored) {
            }
        });
    }

    /** Resolves a human-readable application label for {@code packageName}. */
    public String resolveAppLabel(String packageName) {
        if (packageName == null || packageName.isBlank()) return "";
        try {
            PackageManager pm = appContext.getPackageManager();
            ApplicationInfo info = pm.getApplicationInfo(packageName, 0);
            CharSequence label = pm.getApplicationLabel(info);
            if (label != null && label.length() > 0) return label.toString();
        } catch (PackageManager.NameNotFoundException | RuntimeException ignored) {
        }
        int dot = packageName.lastIndexOf('.');
        return dot >= 0 && dot + 1 < packageName.length() ? packageName.substring(dot + 1) : packageName;
    }

    /** Notifies the underlying speech host when the overlay sheet becomes visible. */
    public void onSheetVisible() {
        synchronized (speechLock) {
            if (speechHost != null) speechHost.onOverlayShow();
        }
    }

    /** Notifies the underlying speech host when the overlay sheet collapses. */
    public void onSheetCollapsed() {
        if (listening.get()) {
            stopVoiceCapture();
        }
        synchronized (speechLock) {
            if (speechHost != null) speechHost.onOverlayHide();
        }
    }

    @Override public void close() {
        if (!closed.compareAndSet(false, true)) return;
        cancelActiveTurn();
        synchronized (speechLock) {
            if (speechHost != null) {
                speechHost.close();
                speechHost = null;
            }
        }
        bridgeClient.disconnect();
        worker.shutdownNow();
    }

    private void runTurn(String prompt, ScreenSnapshot screen, boolean seeScreen, boolean speakReply) {
        try {
            AlphaVoiceInteractionService.ensureResidentAgentStarted(appContext);
            String convId = ensureConversationId();
            if (convId.isEmpty()) {
                listener.onAssistantError("Alpha agent is starting up. Try again in a moment.");
                return;
            }
            String enrichedPrompt = buildEnrichedPrompt(prompt, screen, seeScreen);
            JSONObject payload = new JSONObject().put("text", enrichedPrompt);
            if (seeScreen && screen != null && screen.canShare()) {
                JSONObject meta = new JSONObject()
                    .put("packageName", screen.packageName)
                    .put("appLabel", screen.appLabel);
                if (screen.webUri != null) meta.put("webUri", screen.webUri);
                payload.put("metadata", new JSONObject().put("overlayContext", meta));
            }
            streamTurn(convId, payload.toString().getBytes(StandardCharsets.UTF_8), screen, speakReply);
        } catch (Exception failed) {
            Log.w(TAG, "Overlay turn failed: " + failed.getMessage());
            listener.onAssistantError("Could not reach Alpha right now.");
        }
    }

    private String ensureConversationId() throws Exception {
        if (!conversationId.isEmpty()) return conversationId;
        AgentChannel.Response created = AgentService.channel()
            .request(CallerKind.RENDERER, "POST", "/api/conversations", "{}".getBytes(StandardCharsets.UTF_8))
            .get(CONTROL_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        if (created == null || created.status() < 200 || created.status() >= 300 || created.body() == null) {
            return "";
        }
        String raw = new String(created.body(), StandardCharsets.UTF_8);
        JSONObject json = raw.isBlank() ? new JSONObject() : new JSONObject(raw);
        JSONObject conv = json.optJSONObject("conversation");
        String id = conv != null ? conv.optString("id", "") : json.optString("id", "");
        if (!id.isEmpty()) {
            conversationId = id;
        }
        return id;
    }

    private String buildEnrichedPrompt(String prompt, ScreenSnapshot screen, boolean seeScreen) {
        if (!seeScreen || screen == null || !screen.canShare()) {
            return prompt;
        }
        StringBuilder contextBlock = new StringBuilder();
        if (!screen.summary.isEmpty()) {
            contextBlock.append(screen.summary);
        }
        if (shouldAttachVisionDescription(prompt, screen)) {
            String visionSummary = describeCurrentScreen(screen);
            if (!visionSummary.isEmpty()) {
                if (contextBlock.length() > 0) contextBlock.append('\n');
                contextBlock.append("Visual description: ").append(visionSummary);
            }
        }
        if (contextBlock.length() == 0) {
            return prompt;
        }
        return "[Screen context]\n" + contextBlock + "\n[/Screen context]\n\n" + prompt;
    }

    private boolean shouldAttachVisionDescription(String prompt, ScreenSnapshot screen) {
        if (screen == null || !screen.canShare()) return false;
        if (screen.readableNodes < 3) return true;
        String lower = prompt.toLowerCase(Locale.ROOT);
        return lower.contains("screen")
            || lower.contains("see")
            || lower.contains("look")
            || lower.contains("image")
            || lower.contains("photo")
            || lower.contains("picture")
            || lower.contains("chart")
            || lower.contains("describe");
    }

    private String describeCurrentScreen(ScreenSnapshot screen) {
        if (screen == null || !screen.canShare()) return "";
        try {
            AlphaLocalInferenceHost host = AlphaLocalInferenceHost.shared(appContext);
            if (!host.isVisionAvailable()) return "";
            byte[] jpeg = captureScreenJpeg();
            if (jpeg == null || jpeg.length == 0) return "";
            String described = host.describeImage(null, jpeg, "Briefly describe what is visible on this phone screen.");
            return described == null ? "" : truncate(described.trim(), 400);
        } catch (IOException | RuntimeException unavailable) {
            return "";
        }
    }

    private byte[] captureScreenJpeg() {
        if (bridgeClient.connect(500L) && bridgeClient.supportsCaptureDisplay()) {
            byte[] bytes = bridgeClient.captureDisplayBytes(Display.DEFAULT_DISPLAY, 720, 70);
            if (bytes != null && bytes.length > 0) return bytes;
        }
        AlphaAccessibilityService service = AlphaAccessibilityService.live();
        if (service == null) return null;
        AlphaAccessibilityService.ScreenshotCapture shot = service.captureTier1Screenshot(720, 70);
        if (shot == null || shot.base64Jpeg == null || shot.base64Jpeg.isEmpty()) return null;
        return android.util.Base64.decode(shot.base64Jpeg, android.util.Base64.DEFAULT);
    }

    private void streamTurn(String convId, byte[] body, ScreenSnapshot screen, boolean speakReply) throws Exception {
        StringBuilder sseRemainder = new StringBuilder();
        StringBuilder replyBuilder = new StringBuilder();
        AtomicBoolean errorReported = new AtomicBoolean(false);
        String path = "/api/conversations/" + convId + "/messages/stream";
        Object lock = new Object();
        java.util.concurrent.CompletableFuture<Void> done = new java.util.concurrent.CompletableFuture<>();
        AgentChannel.Call call = AgentService.channel().requestStream(
            CallerKind.RENDERER,
            "POST",
            path,
            body,
            Map.of(),
            new AgentChannel.Listener() {
                @Override public void head(String id, long index, int status, Map<String, String> headers) {
                    if (status >= 400 && errorReported.compareAndSet(false, true)) {
                        listener.onAssistantError("Alpha returned status " + status + ".");
                    }
                }

                @Override public void chunk(String id, long index, byte[] data) {
                    if (data == null || data.length == 0) return;
                    String text = new String(data, StandardCharsets.UTF_8);
                    synchronized (lock) {
                        sseRemainder.append(text);
                        int newline;
                        while ((newline = sseRemainder.indexOf("\n")) >= 0) {
                            String line = sseRemainder.substring(0, newline).trim();
                            sseRemainder.delete(0, newline + 1);
                            consumeSseLine(line, replyBuilder, screen);
                        }
                    }
                }

                @Override public void event(String id, long index, JSONObject event) {
                    if (event == null) return;
                    synchronized (lock) {
                        consumeEventObject(event, replyBuilder, screen);
                    }
                }

                @Override public void settled(String id, Outcome outcome, byte[] replyBody) {
                    synchronized (lock) {
                        if (sseRemainder.length() > 0) {
                            consumeSseLine(sseRemainder.toString().trim(), replyBuilder, screen);
                            sseRemainder.setLength(0);
                        }
                        if (replyBuilder.length() == 0 && replyBody != null && replyBody.length > 0) {
                            String fallback = extractTextFromJson(new String(replyBody, StandardCharsets.UTF_8));
                            if (!fallback.isEmpty()) replyBuilder.append(fallback);
                        }
                    }
                    activeCall.compareAndSet(activeCall.get(), null);
                    String finalText;
                    synchronized (lock) {
                        finalText = replyBuilder.toString().trim();
                    }
                    if (errorReported.get()) {
                        refreshControlState();
                        done.complete(null);
                        return;
                    }
                    if (outcome != null && outcome.kind() != OutcomeKind.RESPONSE && finalText.isEmpty()) {
                        listener.onAssistantError("Alpha could not complete that turn.");
                    } else {
                        if (speakReply && !finalText.isEmpty()) {
                            speakText(finalText);
                        }
                        listener.onAssistantDone(finalText, speakReply && !finalText.isEmpty());
                    }
                    refreshControlState();
                    done.complete(null);
                }
            }
        );
        activeCall.set(call);
        try {
            done.get(CHAT_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } finally {
            activeCall.compareAndSet(call, null);
            call.close();
        }
    }

    private void consumeSseLine(String line, StringBuilder replyBuilder, ScreenSnapshot screen) {
        if (line.isEmpty() || line.startsWith(":") || line.startsWith("event:")) return;
        String payload = line.startsWith("data:") ? line.substring(5).trim() : line;
        if (payload.isEmpty() || "[DONE]".equals(payload)) return;
        try {
            JSONObject obj = new JSONObject(payload);
            consumeEventObject(obj, replyBuilder, screen);
        } catch (JSONException notJson) {
            if (!line.startsWith("id:")) {
                replyBuilder.append(payload);
                listener.onAssistantDelta(replyBuilder.toString());
            }
        }
    }

    private void consumeEventObject(JSONObject obj, StringBuilder replyBuilder, ScreenSnapshot screen) {
        String type = obj.optString("type", "");
        if ("token".equals(type) || "chunk".equals(type) || "delta".equals(type)) {
            String fullText = obj.optString("fullText", "");
            if (!fullText.isEmpty()) {
                replyBuilder.setLength(0);
                replyBuilder.append(fullText);
                listener.onAssistantDelta(fullText);
                return;
            }
            String token = firstNonBlank(obj.optString("text", ""), obj.optString("delta", ""), obj.optString("content", ""));
            if (!token.isEmpty()) {
                replyBuilder.append(token);
                listener.onAssistantDelta(replyBuilder.toString());
            }
            return;
        }
        if ("done".equals(type) || "message".equals(type) || "final".equals(type)) {
            String full = firstNonBlank(obj.optString("fullText", ""), obj.optString("text", ""), obj.optString("content", ""), extractNestedText(obj));
            if (!full.isEmpty()) {
                replyBuilder.setLength(0);
                replyBuilder.append(full);
                listener.onAssistantDelta(replyBuilder.toString());
            }
        } else {
            String fullText = obj.optString("fullText", "");
            if (!fullText.isEmpty()) {
                replyBuilder.setLength(0);
                replyBuilder.append(fullText);
                listener.onAssistantDelta(fullText);
            } else {
                String token = firstNonBlank(obj.optString("delta", ""), obj.optString("text", ""), obj.optString("content", ""));
                if (!token.isEmpty()) {
                    replyBuilder.append(token);
                    listener.onAssistantDelta(replyBuilder.toString());
                }
            }
        }
        String code = obj.optString("code", "");
        if ("LEASE_REQUIRED".equals(code) && screen != null && screen.canShare()) {
            listener.onLeaseRequested(screen.packageName, screen.appLabel);
        }
    }

    private boolean isLocalVoiceMode() {
        String voicePref = AlphaPreferencesProvider.readForCore(appContext, KEY_VOICE_MODE);
        if (voicePref != null) {
            String trimmed = voicePref.trim().toLowerCase(Locale.ROOT);
            if ("local".equals(trimmed)) return true;
            if ("cloud".equals(trimmed)) return false;
        }
        String aiPref = AlphaPreferencesProvider.readForCore(appContext, AlphaIpcContract.KEY_AI_MODE);
        if (aiPref != null && "local".equals(aiPref.trim().toLowerCase(Locale.ROOT))) {
            return true;
        }
        return AlphaAgentService.isLocalAiMode(appContext);
    }

    private AlphaCoreSpeechHost ensureSpeechHost() {
        synchronized (speechLock) {
            if (speechHost == null) {
                speechHost = new AlphaCoreSpeechHost(appContext, (pluginName, eventName, data) -> {
                    if ("transcript".equals(eventName) && data != null) {
                        String text = data.optString("text", "").trim();
                        if (!text.isEmpty()) {
                            listener.onVoiceTranscript(text);
                        }
                    }
                });
            }
            return speechHost;
        }
    }

    private void startVoiceCapture() {
        String plugin = isLocalVoiceMode() ? "AlphaVoiceCloud" : "ElizaCloudSpeech";
        activeVoicePlugin = plugin;
        AlphaCoreSpeechHost host = ensureSpeechHost();
        listening.set(true);
        listener.onVoiceState(true, "Listening...");
        String callId = "overlay-rec-" + UUID.randomUUID();
        host.dispatch(
            plugin,
            "startRecording",
            callId,
            new JSONObject(),
            result -> {
                String recId = result == null ? "" : result.optString("recordingId", "");
                activeRecordingId = recId;
                listener.onVoiceState(true, "Listening (" + ("AlphaVoiceCloud".equals(plugin) ? "On-device" : "Cloud") + ")...");
            },
            (code, message) -> {
                listening.set(false);
                activeRecordingId = "";
                listener.onVoiceState(false, message == null ? "Voice unavailable" : message);
            }
        );
    }

    private void stopVoiceCapture() {
        listening.set(false);
        String recordingId = activeRecordingId;
        activeRecordingId = "";
        String plugin = activeVoicePlugin;
        listener.onVoiceState(false, "Transcribing...");
        AlphaCoreSpeechHost host = ensureSpeechHost();
        host.dispatch(
            plugin,
            "stopRecording",
            "overlay-stop-" + UUID.randomUUID(),
            new JSONObject(),
            ignored -> transcribeRecording(host, plugin, recordingId),
            (code, message) -> listener.onVoiceState(false, "")
        );
    }

    private void transcribeRecording(AlphaCoreSpeechHost host, String plugin, String recordingId) {
        if (recordingId == null || recordingId.isEmpty()) {
            listener.onVoiceState(false, "");
            return;
        }
        JSONObject opts = new JSONObject();
        try {
            opts.put("requestId", "overlay-asr-" + UUID.randomUUID());
            opts.put("recordingId", recordingId);
            opts.put("automatic", false);
        } catch (JSONException ignored) {
        }
        String method = "AlphaVoiceCloud".equals(plugin) ? "transcribeLocalRecording" : "transcribeRecording";
        host.dispatch(
            plugin,
            method,
            "overlay-tx-" + UUID.randomUUID(),
            opts,
            result -> {
                String text = result == null ? "" : result.optString("text", "").trim();
                listener.onVoiceState(false, "");
                if (!text.isEmpty()) {
                    listener.onVoiceTranscript(text);
                }
            },
            (code, message) -> listener.onVoiceState(false, message == null ? "" : message)
        );
    }

    private void speakText(String text) {
        if (!isLocalVoiceMode()) return;
        AlphaCoreSpeechHost host = ensureSpeechHost();
        String requestId = "overlay-tts-" + UUID.randomUUID();
        JSONObject opts = new JSONObject();
        try {
            opts.put("requestId", requestId);
            opts.put("text", truncate(text, 600));
            opts.put("replace", true);
        } catch (JSONException ignored) {
        }
        host.dispatch(
            "AlphaVoiceCloud",
            "synthesizeLocal",
            requestId,
            opts,
            result -> {
                String playbackId = result == null ? "" : result.optString("playbackId", "");
                if (playbackId.isEmpty()) return;
                JSONObject playOpts = new JSONObject();
                try {
                    playOpts.put("playbackId", playbackId);
                    playOpts.put("replace", true);
                } catch (JSONException ignored) {
                }
                host.dispatch("AlphaVoiceCloud", "play", "overlay-play-" + requestId, playOpts, r -> {}, (c, m) -> {});
            },
            (code, message) -> {}
        );
    }

    private static String extractNestedText(JSONObject obj) {
        JSONObject msg = obj.optJSONObject("message");
        if (msg != null) {
            return firstNonBlank(msg.optString("text", ""), msg.optString("content", ""));
        }
        JSONArray messages = obj.optJSONArray("messages");
        if (messages != null && messages.length() > 0) {
            JSONObject last = messages.optJSONObject(messages.length() - 1);
            if (last != null) return firstNonBlank(last.optString("text", ""), last.optString("content", ""));
        }
        return "";
    }

    private static String extractTextFromJson(String raw) {
        if (raw == null || raw.isBlank()) return "";
        try {
            JSONObject obj = new JSONObject(raw);
            return firstNonBlank(obj.optString("text", ""), obj.optString("content", ""), extractNestedText(obj));
        } catch (JSONException ignored) {
            return "";
        }
    }

    private static String firstNonBlank(String... candidates) {
        for (String candidate : candidates) {
            if (candidate != null && !candidate.isBlank()) return candidate;
        }
        return "";
    }

    private static String truncate(String value, int maxChars) {
        if (value == null || value.length() <= maxChars) return value == null ? "" : value;
        return value.substring(0, maxChars);
    }
}
