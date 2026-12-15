package ai.alphacompute.alphaphone.overlay;

import static ai.alphacompute.alphaphone.overlay.AlphaHeadlessDeviceActionClient.*;

import ai.alphacompute.alphaphone.AlphaAgentService;
import ai.alphacompute.alphaphone.AlphaAgentService.Session;
import ai.alphacompute.alphaphone.AlphaMediaEnrollmentPlugin;
import ai.alphacompute.alphaphone.BuildConfig;
import ai.alphacompute.ipc.AlphaIpcContract;
import ai.alphacompute.ipc.AlphaSuitePolicy;
import ai.alphacompute.ipc.IAlphaControlUpgradeVisit;
import ai.eliza.os.agent.AgentService;
import ai.eliza.os.agent.ChannelPolicy.CallerKind;
import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.LongSupplier;
import org.json.JSONArray;
import org.json.JSONObject;

/** One short-lived review in signed Settings. Credentials and enrollment details stay inside Core. */
public final class AlphaControlUpgrade {
    private static final AtomicReference<Ticket> pending = new AtomicReference<>();
    public static final String DETAIL = "x-eliza-device-context";
    static final String ERROR_DEVICE_BUSY = "device_busy";
    static final String ERROR_REGISTRATION_CHANGED = "registration_changed";
    static final String ERROR_CONFLICT = "conflict";
    private static final String HASH = "[a-f0-9]{64}";

    public static boolean reserved(JSONObject options) {
        if (AlphaIpcContract.CONTROL_UPGRADE_ROUTE.equals(AlphaSuitePolicy.normalizePath(options.optString("path")))) return true;
        JSONObject headers = options.optJSONObject("headers");
        if (headers == null) return false;
        for (var names = headers.keys(); names.hasNext();) {
            if (DETAIL.equalsIgnoreCase(names.next().trim())) return true;
        }
        return false;
    }

    interface Visit {
        boolean current() throws Exception;
        boolean claim(boolean notes, boolean system) throws Exception;
    }

    private record Identity(String agent, String subject, String enrollment, String scope) {}
    private record ContextProof(Identity identity, String revision, List<String> registered) {}
    private record Proposal(ContextProof before, List<String> additions) {}
    private record HttpReply(int status, JSONObject body) {
        String errorCode() {
            if (body == null) return null;
            String code = body.optString("error", "").trim();
            return code.isEmpty() ? null : code;
        }
    }
    record ConfirmOutcome(String enrollmentId, String error) {}
    record Ticket(Object visit, Session owner, String token, long expires, Proposal proposal) {
        boolean notes() { return proposal.additions().contains(CAP_NOTES_ORGANIZE_V1); }
        boolean system() { return proposal.additions().contains(CAP_SYSTEM_CONTROLS_V1); }
    }

    private final Rpc rpc;
    private final KeyProvider existing;
    private final Function<Set<String>, List<String>> supported;
    private final LongSupplier clock;
    private final Visit visit;
    private final Session owner;

    AlphaControlUpgrade(Rpc rpc, KeyProvider existing, Function<Set<String>, List<String>> supported,
        LongSupplier clock, Visit visit, Session owner) {
        this.rpc = rpc;
        this.existing = existing;
        this.supported = supported;
        this.clock = clock;
        this.visit = visit;
        this.owner = owner;
    }

    private static AlphaHeadlessDeviceActionClient idle() throws Exception {
        FutureTask<AlphaHeadlessDeviceActionClient> read = new FutureTask<>(AlphaFloatingOverlayController::idleControls);
        if (!new Handler(Looper.getMainLooper()).post(read)) return null;
        try {
            return read.get(1, TimeUnit.SECONDS);
        } finally {
            read.cancel(false);
        }
    }

    public static Bundle request(Context context, String method, Bundle args) {
        boolean read = AlphaIpcContract.CONTROL_UPGRADE_READ.equals(method);
        if (!BuildConfig.ALPHA_CORE_HEADLESS || Looper.myLooper() == Looper.getMainLooper() || args == null
            || (!read && !AlphaIpcContract.CONTROL_UPGRADE_CONFIRM.equals(method))) return null;
        try {
            if (!args.keySet().equals(read ? Set.of("visit") : Set.of("visit", "token"))) return null;
            var binder = args.getBinder("visit");
            var callback = IAlphaControlUpgradeVisit.Stub.asInterface(binder);
            if (callback == null || !AlphaIpcContract.isInteractiveAndUnlocked(context)) return null;
            var owner = AlphaAgentService.servingSession(context);
            if (owner == null || owner.epoch() <= 0) return null;
            var client = idle();
            if (client == null) return null;
            Visit visit = new Visit() {
                @Override public boolean current() throws Exception {
                    return binder.isBinderAlive() && AlphaIpcContract.isInteractiveAndUnlocked(context)
                        && AlphaAgentService.hasCloudCredentials(context) && client == idle()
                        && owner.equals(AlphaAgentService.servingSession(context)) && callback.current(owner.epoch());
                }
                @Override public boolean claim(boolean notes, boolean system) throws Exception {
                    return callback.claim(notes, system);
                }
            };
            Rpc rpc = (verb, path, body, headers) -> AlphaAgentService.requestChecked(
                AgentService.channel(), owner.epoch(),
                AlphaIpcContract.CONTROL_UPGRADE_ROUTE.equals(path) ? CallerKind.NATIVE : CallerKind.RENDERER,
                verb, path, body, headers);
            var review = new AlphaControlUpgrade(rpc, slot -> AlphaMediaEnrollmentPlugin.existingKeyForSlot(context, slot),
                names -> client.reviewableControlAdditions(owner.epoch(), names), SystemClock::elapsedRealtime, visit, owner);
            Bundle result = new Bundle();
            if (read) {
                Ticket ticket = review.prepare(binder);
                if (ticket == null) return null;
                new Handler(Looper.getMainLooper()).postDelayed(() -> pending.compareAndSet(ticket, null), 60_000);
                result.putString("token", ticket.token());
                result.putBoolean("notes", ticket.notes());
                result.putBoolean("system", ticket.system());
            } else {
                ConfirmOutcome outcome = review.confirmWithOutcome(binder, args.getString("token"));
                if (outcome.enrollmentId() != null) {
                    result.putBoolean(AlphaIpcContract.PREF_RESULT_OK, true);
                } else if (outcome.error() != null) {
                    result.putBoolean(AlphaIpcContract.PREF_RESULT_OK, false);
                    result.putString(AlphaIpcContract.CONTROL_UPGRADE_ERROR, outcome.error());
                } else {
                    return null;
                }
            }
            return result;
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            return null;
        } catch (Exception unavailable) {
            return null;
        }
    }

    Ticket prepare(Object binder) throws Exception {
        Proposal proposal = inspect();
        if (proposal == null || !visit.current()) return null;
        var ticket = new Ticket(binder, owner, UUID.randomUUID().toString(), clock.getAsLong() + 60_000, proposal);
        pending.set(ticket);
        return ticket;
    }

    String confirm(Object binder, String token) throws Exception {
        return confirmWithOutcome(binder, token).enrollmentId();
    }

    ConfirmOutcome confirmWithOutcome(Object binder, String token) throws Exception {
        Ticket ticket = pending.get();
        if (ticket == null || ticket.visit() != binder || !ticket.token().equals(token)
            || !pending.compareAndSet(ticket, null) || !owner.equals(ticket.owner())
            || clock.getAsLong() >= ticket.expires() || !ticket.proposal().equals(inspect())) {
            return new ConfirmOutcome(null, null);
        }
        var before = ticket.proposal().before();
        var identity = before.identity();
        var additions = ticket.proposal().additions();
        String key = existing.keyForSlot(slotForDevice(identity.agent()));
        if (key == null || !key.matches(HASH)) return new ConfirmOutcome(null, null);
        var headers = Map.<String, Object>of(HEADER_DEVICE_ID, identity.agent(), HEADER_DEVICE_KEY, key,
            HEADER_DEVICE_CAPABILITIES, String.join(",", additions));
        byte[] body = new JSONObject().put("registrationRevision", before.revision())
            .put("addedCapabilities", new JSONArray(additions)).put("ownerConfirmed", true)
            .toString().getBytes(StandardCharsets.UTF_8);
        if (!visit.current() || clock.getAsLong() >= ticket.expires() || !visit.claim(ticket.notes(), ticket.system())
            || !visit.current() || clock.getAsLong() >= ticket.expires()) {
            return new ConfirmOutcome(null, null);
        }
        HttpReply upgradeReply = callReply(AlphaIpcContract.CONTROL_UPGRADE_ROUTE, headers, body);
        if (upgradeReply != null && upgradeReply.status() == 409) {
            if (!visit.current()) return new ConfirmOutcome(null, null);
            String code = upgradeReply.errorCode();
            return new ConfirmOutcome(null, code == null ? ERROR_CONFLICT : code);
        }
        var receipt = parse(upgradeReply != null && upgradeReply.status() == 200 ? upgradeReply.body() : null,
            identity.agent(), identity.subject());
        var expected = new ArrayList<>(before.registered());
        expected.addAll(additions);
        if (receipt == null || !identity.equals(receipt.identity()) || before.revision().equals(receipt.revision())
            || !expected.equals(receipt.registered()) || !visit.current()) {
            return new ConfirmOutcome(null, null);
        }
        return receipt.equals(detail(identity.agent(), identity.subject(), key)) && visit.current()
            ? new ConfirmOutcome(identity.enrollment(), null) : new ConfirmOutcome(null, null);
    }

    private Proposal inspect() throws Exception {
        if (!visit.current()) return null;
        JSONObject offered = call(ROUTE_CAPABILITIES, Map.of(), null);
        if (offered == null || !Integer.valueOf(1).equals(offered.opt("protocol"))
            || !(offered.opt("agentId") instanceof String agent) || agent.isBlank()
            || !(offered.opt("identityId") instanceof String subject) || subject.isBlank()
            || !(offered.opt("deviceActions") instanceof JSONObject actions)
            || !Integer.valueOf(1).equals(actions.opt("protocol"))) return null;
        List<String> names = names(actions.optJSONArray("capabilities"));
        if (names == null) return null;
        var candidates = supported.apply(Set.copyOf(names));
        if (candidates.isEmpty() || !visit.current()) return null;
        String key = existing.keyForSlot(slotForDevice(agent));
        if (key == null || !key.matches(HASH) || !visit.current()) return null;
        var before = detail(agent, subject, key);
        if (before == null) return null;
        List<String> additions = new ArrayList<>(candidates);
        additions.removeAll(before.registered());
        return additions.isEmpty() ? null : new Proposal(before, List.copyOf(additions));
    }

    private ContextProof detail(String agent, String subject, String key) throws Exception {
        return parse(call(ROUTE_CONTEXT, Map.of(HEADER_DEVICE_ID, agent, HEADER_DEVICE_KEY, key,
            DETAIL, "registered-capabilities-v1"), null), agent, subject);
    }

    private static ContextProof parse(JSONObject context, String agent, String subject) {
        if (context == null || !agent.equals(context.opt("agentId")) || !agent.equals(context.opt("installationId"))
            || !subject.equals(context.opt("subjectUserId"))
            || !(context.opt("enrollmentId") instanceof String enrollment) || !enrollment.matches(HASH)
            || !(context.opt("scope") instanceof String scope) || !scope.matches(HASH)
            || !(context.opt("registrationRevision") instanceof String revision) || !revision.matches(HASH)) return null;
        List<String> registered = names(context.optJSONArray("registeredCapabilities"));
        return registered == null ? null : new ContextProof(new Identity(agent, subject, enrollment, scope), revision, registered);
    }

    private static List<String> names(JSONArray array) {
        if (array == null) return null;
        List<String> names = new ArrayList<>();
        for (int i = 0; i < array.length(); i++) {
            if (!(array.opt(i) instanceof String name) || name.isBlank() || names.contains(name)) return null;
            names.add(name);
        }
        return List.copyOf(names);
    }

    private JSONObject call(String route, Map<String, Object> headers, byte[] body) throws Exception {
        HttpReply reply = callReply(route, headers, body);
        return reply != null && reply.status() == 200 ? reply.body() : null;
    }

    private HttpReply callReply(String route, Map<String, Object> headers, byte[] body) throws Exception {
        var response = rpc.request(body == null ? "GET" : "POST", route, body, headers);
        try {
            var reply = response.get(4, TimeUnit.SECONDS);
            if (reply == null) return null;
            JSONObject json = null;
            if (reply.body() != null && reply.body().length > 0) {
                try {
                    json = new JSONObject(new String(reply.body(), StandardCharsets.UTF_8));
                } catch (Exception ignored) {
                }
            }
            return new HttpReply(reply.status(), json);
        } finally {
            response.cancel(false);
        }
    }
}
