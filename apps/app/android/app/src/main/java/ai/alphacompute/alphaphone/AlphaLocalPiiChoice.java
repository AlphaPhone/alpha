// spec/app/settings/localPii.md, "Story: Enable or disable local PII redaction and load or unload its model"
package ai.alphacompute.alphaphone;

import ai.alphacompute.ipc.AlphaIpcContract;
import ai.alphacompute.ipc.AlphaSuitePolicy;
import ai.eliza.os.agent.AgentChannel;
import ai.eliza.os.agent.AgentService;
import ai.eliza.os.agent.ChannelPolicy.CallerKind;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Bundle;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONObject;

public final class AlphaLocalPiiChoice {
    static final String STARTUP = "ALPHA_PENDING_LOCAL_PII";
    private static volatile long launches;
    private static final Object LOCK = new Object();
    private static final String FILE = "alpha-local-pii";

    private AlphaLocalPiiChoice() {}

    record Choice(String revision, boolean enabled, boolean pending) {
        static Choice read(SharedPreferences store, String scope) {
            return new Choice(store.getString(scope, ""), store.getBoolean(scope + ".enabled", true),
                store.getBoolean(scope + ".pending", false));
        }

        Choice save(SharedPreferences store, String scope, boolean on, boolean waiting) {
            if (!equals(read(store, scope))) return null;
            String id = waiting || revision.isEmpty() ? UUID.randomUUID().toString() : revision;
            var next = new Choice(id, on, waiting);
            if (next.write(store, scope)) return next;
            write(store, scope);
            return null;
        }

        private boolean write(SharedPreferences store, String scope) {
            return store.edit().putString(scope, revision).putBoolean(scope + ".enabled", enabled)
                .putBoolean(scope + ".pending", pending).commit();
        }

        String token(AlphaAgentCredentials.PreferenceVisit visit) {
            return UUID.nameUUIDFromBytes((visit.scope() + ":" + visit.generation() + ":" + visit.credential() + ":" + revision + ":" + launches).getBytes(StandardCharsets.UTF_8)).toString();
        }
    }

    private static SharedPreferences store(Context app) {
        return app.getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    private static AlphaAgentCredentials.PreferenceVisit offlineVisit(Context app) {
        if (!AlphaAgentService.isUnlockedForegroundUser(app) || !AlphaIpcContract.isInteractiveAndUnlocked(app)
            || AgentService.channel().policy().servingEpoch() > 0) return null;
        String state = AlphaAgentService.status(app).optString("state");
        if (!"stopped".equals(state) && !"failed".equals(state)) return null;
        return AlphaAgentCredentials.preferenceVisit(app);
    }

    @SuppressWarnings("deprecation")
    public static Bundle offline(Context app, boolean choose, Bundle args) {
        long before = launches;
        var visit = offlineVisit(app);
        if (visit == null) return null;
        String scope = visit.scope();
        var prefs = store(app);
        Bundle result = new Bundle();
        synchronized (LOCK) {
            if (before != launches) return null;
            var current = Choice.read(prefs, scope);
            if (choose) {
                if (args == null || !current.token(visit).equals(args.getString("token"))
                    || !(args.get("enabled") instanceof Boolean enabled) || !visit.equals(offlineVisit(app))) return null;
                current = current.save(prefs, scope, enabled, true);
                if (current == null) return null;
            }
            result.putBoolean("known", !current.revision().isEmpty());
            result.putBoolean("enabled", current.enabled());
            result.putBoolean("pending", current.pending());
            result.putString("token", current.token(visit));
        }
        return visit.equals(offlineVisit(app)) ? result : null;
    }

    static void launch(Context app, Map<String, String> env, String scope) {
        env.remove(STARTUP);
        synchronized (LOCK) {
            launches++;
            var choice = Choice.read(store(app), scope);
            if (!choice.revision().isEmpty()) env.put(STARTUP, Boolean.toString(choice.enabled()));
        }
    }

    public static final class Receipt {
        private final Context app;
        private final AlphaAgentService.Session session;
        private final SharedPreferences prefs;
        private final Choice expected;
        private final AlphaAgentCredentials.PreferenceVisit visit;

        private Receipt(Context app, AlphaAgentService.Session session, SharedPreferences prefs, Choice expected,
                        AlphaAgentCredentials.PreferenceVisit visit) {
            this.prefs = prefs;
            this.visit = visit;
            this.app = app;
            this.session = session;
            this.expected = expected;
        }

        public boolean superseded() {
            return !expected.revision().equals(prefs.getString(session.ownerScope(), ""));
        }

        public byte[] reconcile(long status, byte[] data) {
            if (status != 200) return data;
            if (data == null || data.length > 1024) return null;
            try {
                var body = new JSONObject(new String(data, StandardCharsets.UTF_8));
                if (body.length() != 3 || !(body.opt("enabled") instanceof Boolean on)
                    || !(body.opt("loaded") instanceof Boolean loaded)
                    || !(body.opt("available") instanceof Boolean available) || loaded && (!available || !on)) return null;
                synchronized (LOCK) {
                    String scope = session.ownerScope();
                    var current = Choice.read(prefs, scope);
                    if (!expected.revision().equals(current.revision()) || !visit.equals(AlphaAgentCredentials.preferenceVisit(app))
                        || !session.equals(AlphaAgentService.servingSession(app))) return null;
                    if (!current.revision().isEmpty() && current.enabled() != on) {
                        return new JSONObject().put("enabled", expected.enabled()).put("loaded", false)
                            .put("available", false).toString().getBytes(StandardCharsets.UTF_8);
                    }
                    if (available && on.equals(loaded) && (current.pending() || current.revision().isEmpty())
                        && current.save(prefs, scope, on, false) == null) return null;
                    return data;
                }
            } catch (org.json.JSONException malformed) {
                return null;
            }
        }
    }

    public static Receipt begin(Context app, AlphaAgentService.Session session, String method, byte[] body) {
        var visit = AlphaAgentCredentials.preferenceVisit(app);
        if (visit == null || !session.ownerScope().equals(visit.scope())) return null;
        String scope = session.ownerScope();
        var prefs = store(app);
        synchronized (LOCK) {
            var choice = Choice.read(prefs, scope);
            if (!visit.equals(AlphaAgentCredentials.preferenceVisit(app)) || !session.equals(AlphaAgentService.servingSession(app))) return null;
            if ("POST".equals(method)) {
                if (body == null || !AlphaIpcContract.isInteractiveAndUnlocked(app)) return null;
                String text = new String(body, StandardCharsets.UTF_8);
                boolean enabled = "{\"enabled\":true}".equals(text);
                if (!enabled && !"{\"enabled\":false}".equals(text)) return null;
                choice = choice.save(prefs, scope, enabled, true);
                if (choice == null) return null;
            }
            return new Receipt(app, session, prefs, choice, visit);
        }
    }

    static void ready(Context app) {
        CompletableFuture.runAsync(() -> {
            var session = AlphaAgentService.servingSession(app);
            if (session == null) return;
            Receipt receipt = begin(app, session, "GET", null);
            if (receipt == null || !receipt.expected.pending()) return;
            var request = new AtomicReference<CompletableFuture<AgentChannel.Response>>();
            AlphaAgentService.dispatchMode(app, session, () -> request.set(AlphaAgentService.requestChecked(
                AgentService.channel(), session.epoch(), CallerKind.RENDERER,
                "GET", AlphaSuitePolicy.LOCAL_PII_PATH, new byte[0], Map.of())));
            var reply = request.get();
            if (reply == null) return;
            try {
                var answer = reply.get(10, TimeUnit.SECONDS);
                receipt.reconcile(answer.status(), answer.body());
            } catch (InterruptedException interrupted) {
                reply.cancel(false);
                Thread.currentThread().interrupt();
            } catch (TimeoutException | ExecutionException unavailable) {
                reply.cancel(false);
            }
        });
    }
}
