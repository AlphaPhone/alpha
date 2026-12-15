// spec/app/account/provider.md, "Story: See where my requests go"; spec/app/account/provider.md, "Story: Use my own key"; spec/app/account/provider.md, "Story: Choose Cloud or my key"
package ai.alphacompute.alphaphone;

import ai.alphacompute.alphaphone.AlphaDirectConfigStore.StoredBundle;
import ai.alphacompute.alphaphone.ipc.AlphaPreferencesProvider;
import ai.alphacompute.ipc.AlphaIpcContract;
import ai.alphacompute.ipc.AlphaSuitePolicy;
import ai.alphacompute.ipc.ProviderKeyProbe;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONException;
import org.json.JSONObject;

@CapacitorPlugin(name = "AlphaProviderKeys")
public final class AlphaProviderKeysPlugin extends Plugin {
    private final Session session = new Session();
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final AtomicBoolean checking = new AtomicBoolean();

    private static boolean current(MainActivity host, long visit) {
        return host != null && host == AlphaPage.launcher() && host.composerVisit() == visit
            && !host.isAssistantSurface() && AlphaDevicePlugin.shareForeground(host)
            && !AlphaResetPlugin.RESET.pending(host);
    }

    @PluginMethod public void status(PluginCall call) {
        try {
            if (!(call.getData().opt("ticket") instanceof Integer ticket) || ticket <= 0 ||
                call.getData().length() != 1 || AlphaResetPlugin.RESET.pending(getContext())) {
                throw new IllegalStateException();
            }
            var status = session.status(getContext()).put("ticket", ticket);
            if (AlphaResetPlugin.RESET.pending(getContext())) throw new IllegalStateException();
            call.resolve(JSObject.fromJSONObject(status));
        } catch (Exception unavailable) {
            session.retire();
            call.reject("Could not confirm saved provider keys.");
        }
    }

    @PluginMethod public void check(PluginCall call) {
        MainActivity host = AlphaPage.launcher();
        long ownerVisit = host == null ? -1 : host.composerVisit();
        int ticket = call.getInt("ticket", 0);
        String kind = call.getString("kind");
        String input = call.getString("key", "");
        call.getData().remove("key");
        int expected = call.getInt("expected", -1);
        if (!current(host, ownerVisit) || call.getData().length() != 3) {
            session.retire();
            call.reject("Open Account in the foreground to check a key.");
            return;
        }
        if (!checking.compareAndSet(false, true)) {
            call.reject("A key check is still pending.");
            return;
        }
        int visit = session.begin(ticket);
        Context app = getContext().getApplicationContext();
        worker.execute(() -> {
            try {
                String verdict = session.check(app, visit, ticket, expected, kind, input, (endpoint, auth, key, timeout) -> {
                    if (!current(host, ownerVisit)) throw new IOException();
                    return ProviderKeyProbe.request(endpoint, auth, key, timeout);
                });
                if (!current(host, ownerVisit)) {
                    session.retire();
                    throw new IllegalStateException();
                }
                call.resolve(JSObject.fromJSONObject(new JSONObject().put("ticket", ticket).put("verdict", verdict)));
            } catch (Exception unavailable) {
                call.reject("Could not check this key.");
            } finally {
                checking.set(false);
            }
        });
    }

    @PluginMethod public void drop(PluginCall call) {
        session.drop(call.getInt("ticket", 0));
        call.resolve();
    }

    @PluginMethod public void apply(PluginCall call) {
        try {
            MainActivity host = AlphaPage.launcher();
            long ownerVisit = host == null ? -1 : host.composerVisit();
            if (!current(host, ownerVisit)) {
                session.retire();
                throw new IllegalStateException();
            }
            JSONObject result = session.apply(getContext(), () -> current(host, ownerVisit), call.getData());
            if (!current(host, ownerVisit)) {
                session.retire();
                throw new IllegalStateException();
            }
            if (result == null) call.reject("The agent is busy.");
            else call.resolve(JSObject.fromJSONObject(result));
        } catch (Exception unavailable) {
            call.reject("Could not confirm this provider change.");
        }
    }

    @Override protected void handleOnPause() { session.retire(); }

    @Override protected void handleOnDestroy() {
        session.retire();
        worker.shutdownNow();
    }

    interface Request {
        int get(String endpoint, ProviderKeyProbe.Auth auth, String key, int timeoutMs) throws IOException;
    }

    private record Selection(StoredBundle keys, String mode) {
        static Selection read(Context context) throws JSONException {
            return new Selection(AlphaDirectConfigStore.confirmedKeys(context), AlphaAgentService.resolvedLlmMode(context));
        }

        boolean supportsText() {
            var text = keys.llm();
            return text == null || text.isUsable() && "cerebras".equals(text.provider())
                && ProviderKeyProbe.CEREBRAS.equals(text.baseUrl());
        }

        boolean supportsVoice() {
            var voice = keys.voice();
            return voice == null || voice.isUsable() && "cartesia".equals(voice.provider());
        }

        private static void add(MessageDigest hash, JSONObject summary, String key) {
            hash.update(summary.toString().getBytes(StandardCharsets.UTF_8));
            hash.update((byte) 0);
            byte[] bytes = key.getBytes(StandardCharsets.UTF_8);
            try { hash.update(bytes); }
            finally { Arrays.fill(bytes, (byte) 0); }
            hash.update((byte) 0);
        }

        byte[] fingerprint() throws JSONException {
            try {
                MessageDigest hash = MessageDigest.getInstance("SHA-256");
                hash.update(mode.getBytes(StandardCharsets.UTF_8));
                if (keys.llm() != null) add(hash, keys.llm().toSafeJson(), keys.llm().apiKey());
                hash.update((byte) 0);
                if (keys.voice() != null) add(hash, keys.voice().toSafeJson(), keys.voice().apiKey());
                return hash.digest();
            } catch (NoSuchAlgorithmException impossible) {
                throw new IllegalStateException();
            }
        }

        JSONObject metadata(int revision) throws JSONException {
            boolean text = keys.llm() != null && supportsText();
            boolean voice = keys.voice() != null && supportsVoice();
            String provider = "cloud".equals(mode) ? "CloudAi" : "own-key".equals(mode) && text ? "OwnKey" : "Undecided";
            return new JSONObject().put("mode", provider).put("text", text).put("voice", voice)
                .put("otherText", !supportsText()).put("otherVoice", !supportsVoice()).put("revision", revision);
        }
    }

    static final class Session {
        private static final long LIFETIME_MS = 120_000L;
        private final Handler expiry = new Handler(Looper.getMainLooper());
        private int visit;
        private int revision;
        private byte[] observed;
        private int candidateTicket;
        private String candidateKind;
        private String candidate;
        private long deadline;

        synchronized int visit() { return visit; }

        synchronized void leave() {
            visit++;
            candidate = null;
            expiry.removeCallbacksAndMessages(null);
        }

        synchronized void retire() {
            leave();
            observed = null;
        }

        synchronized int begin(int ticket) {
            leave();
            candidateTicket = ticket;
            return visit;
        }

        synchronized void drop(int ticket) {
            if (candidateTicket > 0 && (candidateTicket == ticket - 1 || candidateTicket == ticket - 2)) leave();
        }

        synchronized JSONObject status(Context context) throws JSONException {
            var live = Selection.read(context);
            byte[] fingerprint = live.fingerprint();
            if (!MessageDigest.isEqual(fingerprint, observed)) {
                leave();
                observed = fingerprint;
                revision++;
            }
            return live.metadata(revision);
        }

        private Selection requireReviewed(Context context, int expected) throws JSONException {
            if (revision != expected || observed == null) throw new IllegalStateException();
            Selection live = Selection.read(context);
            if (!MessageDigest.isEqual(observed, live.fingerprint())) {
                retire();
                throw new IllegalStateException();
            }
            return live;
        }

        String check(Context context, int started, int ticket, int expected, String kind, String input, Request network)
            throws IOException, JSONException {
            boolean voice = "VoiceKey".equals(kind);
            synchronized (this) {
                if (started != visit) return "Unchecked";
                candidate = null;
                candidateTicket = ticket;
                expiry.removeCallbacksAndMessages(null);
                Selection live = requireReviewed(context, expected);
                if (ticket <= 0 || !voice && !"TextKey".equals(kind)) throw new IllegalArgumentException();
                if (!(voice ? live.supportsVoice() : live.supportsText())) throw new IllegalStateException();
            }
            String key = input.trim();
            if (!AlphaDirectConfigStore.isValidApiKey(key) || voice && key.length() < 8) return "Refused";
            int code = voice
                ? network.get(ProviderKeyProbe.CARTESIA, ProviderKeyProbe.Auth.CARTESIA, key, ProviderKeyProbe.TIMEOUT_MS)
                : network.get(ProviderKeyProbe.CEREBRAS + "/models", ProviderKeyProbe.Auth.BEARER, key, ProviderKeyProbe.TIMEOUT_MS);
            synchronized (this) {
                if (visit != started || candidateTicket != ticket) return "Unchecked";
                if (code == 401 || code == 403) return "Refused";
                if (code != 200) return "Unchecked";
                requireReviewed(context, expected);
                candidate = key;
                candidateKind = kind;
                deadline = SystemClock.elapsedRealtime() + LIFETIME_MS;
                expiry.postDelayed(this::leave, LIFETIME_MS);
                return "Accepted";
            }
        }

        synchronized JSONObject apply(Context context, java.util.function.BooleanSupplier current, JSONObject request) throws Exception {
            if (!(request.opt("action") instanceof String action)
                || !(request.opt("ticket") instanceof Integer ticket) || ticket <= 0
                || !(request.opt("expected") instanceof Integer expected) || expected <= 0
                || request.has("kind") && !(request.opt("kind") instanceof String)
                || request.has("mode") && !(request.opt("mode") instanceof String)) throw new IllegalArgumentException();
            String kind = request.optString("kind", "");
            String selection = request.optString("mode", "");
            if (request.length() != 3 + (kind.isEmpty() ? 0 : 1) + (selection.isEmpty() ? 0 : 1)) {
                throw new IllegalArgumentException();
            }
            boolean voice = "VoiceKey".equals(kind);
            Selection reviewed = requireReviewed(context, expected);
            if (!current.getAsBoolean() || (voice && !reviewed.supportsVoice()) ||
                (("TextKey".equals(kind) || "OwnKey".equals(selection)) && !reviewed.supportsText())) {
                throw new IllegalStateException();
            }
            StoredBundle before = reviewed.keys();
            JSONObject replacement;
            switch (action) {
                case "use" -> {
                    if (candidate == null || candidateTicket != ticket - 1 || !kind.equals(candidateKind)
                        || SystemClock.elapsedRealtime() >= deadline
                        || !(selection.isEmpty() || !voice && "OwnKey".equals(selection))
                        || !voice && selection.isEmpty() && "own-key".equals(reviewed.mode())) {
                        throw new IllegalStateException();
                    }
                    replacement = new JSONObject().put("apiKey", candidate).put("enabled", true);
                    leave();
                    if (voice) replacement.put("provider", "cartesia").put("modelId", ProviderKeyProbe.VOICE_MODEL)
                        .put("voiceId", ProviderKeyProbe.VOICE_ID);
                    else replacement.put("provider", "cerebras").put("baseUrl", ProviderKeyProbe.CEREBRAS)
                        .put("model", ProviderKeyProbe.TEXT_MODEL);
                }
                case "remove" -> {
                    if (!selection.isEmpty() || !(voice ? before.voice() != null : "TextKey".equals(kind) && before.llm() != null)) {
                        throw new IllegalStateException();
                    }
                    replacement = null;
                }
                case "select" -> {
                    if (!kind.isEmpty() || !("CloudAi".equals(selection)
                        || "OwnKey".equals(selection) && before.llm() != null)) throw new IllegalStateException();
                    replacement = null;
                }
                default -> throw new IllegalArgumentException();
            }
            Callable<JSONObject> persist = () -> {
                requireReviewed(context, expected);
                if (!current.getAsBoolean()) throw new IllegalStateException();
                String chosen = AlphaIpcContract.KEY_LLM_MODE_CHOSEN;
                String prior = AlphaPreferencesProvider.readForCore(context, chosen);
                boolean stage = !selection.isEmpty() && !"true".equals(prior);
                StoredBundle saved = before;
                try {
                    if (stage && !AlphaPreferencesProvider.writeForCore(context, chosen, "true")) {
                        throw new IllegalStateException();
                    }
                    requireReviewed(context, expected);
                    if (!current.getAsBoolean()) throw new IllegalStateException();
                    if (!"select".equals(action)) {
                        saved = AlphaDirectConfigStore.replaceConfirmed(context, before, voice, replacement);
                    }
                    if (!selection.isEmpty()) {
                        if (!current.getAsBoolean()) throw new IllegalStateException();
                        select(context, selection, saved);
                    }
                    var next = Selection.read(context);
                    if (!saved.equals(next.keys()) || !selection.isEmpty() &&
                        !selection.equals(next.metadata(revision).optString("mode"))) throw new IllegalStateException();
                    observed = next.fingerprint();
                    return next.metadata(++revision).put("ticket", ticket);
                } catch (Exception failed) {
                    if (!selection.isEmpty() && replacement != null && saved != before) {
                        AlphaDirectConfigStore.restoreIfUnselected(context, before, saved, reviewed.mode());
                    }
                    if (stage && reviewed.mode().equals(AlphaAgentService.resolvedLlmMode(context)) &&
                        "true".equals(AlphaPreferencesProvider.readForCore(context, chosen))) {
                        if (prior == null) AlphaPreferencesProvider.removeForCore(context, chosen);
                        else AlphaPreferencesProvider.writeForCore(context, chosen, prior);
                    }
                    throw failed;
                }
            };
            return voice ? persist.call() : AlphaAgentService.editDirectLlm(context, persist);
        }

        private static void select(Context context, String selection, StoredBundle saved) throws JSONException {
            boolean direct = "OwnKey".equals(selection);
            var request = new JSONObject().put("mode", direct ? "own-key" : "cloud");
            if (direct) request.put("directConfig", new JSONObject().put("version", saved.llm().version())
                .put("updatedAtMs", saved.llm().updatedAtMs()));
            var result = new JSONObject(AlphaCorePluginDispatch.invokeSyncJson(context, AlphaSuitePolicy.defaults(),
                "AlphaLocalLlm", "setMode", request.toString()));
            if (!Boolean.TRUE.equals(result.opt("ok"))) throw new IllegalStateException();
        }
    }
}
