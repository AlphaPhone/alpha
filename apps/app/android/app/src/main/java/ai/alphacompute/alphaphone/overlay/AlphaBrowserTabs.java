package ai.alphacompute.alphaphone.overlay;

import ai.alphacompute.alphaphone.AlphaAgentService;
import ai.alphacompute.alphaphone.ipc.AlphaContextRegistryService;
import ai.alphacompute.alphaphone.overlay.AlphaHeadlessDeviceActionClient.BoundAction;
import ai.alphacompute.alphaphone.overlay.AlphaHeadlessDeviceActionClient.BrowserTabOperation;
import ai.alphacompute.alphaphone.overlay.AlphaHeadlessDeviceActionClient.BrowserTurn;
import ai.alphacompute.alphaphone.overlay.AlphaHeadlessDeviceActionClient.ExecutionOutcome;
import ai.alphacompute.control.AlphaUiControlExecutor;
import ai.alphacompute.ipc.AlphaCameraCaptureHandoff;
import ai.alphacompute.ipc.AlphaIpcContract;
import ai.alphacompute.ipc.IAlphaActionCallback;
import ai.alphacompute.ipc.IAlphaBrowserPageSource;
import android.content.Context;
import android.os.Binder;
import android.os.Looper;
import android.os.SystemClock;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import org.json.JSONException;
import org.json.JSONObject;

// spec/app/browser/index.md, "Story: Let the agent open a page"
/** A single command on a live Browser visit. Browser alone holds the tabs and matches the requested one. */
final class AlphaBrowserTabs {
    private static final long DEFAULT_CONTROL_TIMEOUT_MS = 2_500L;
    private static final long MIN_CONTROL_TIMEOUT_MS = 500L;
    private static final long MAX_CONTROL_TIMEOUT_MS = 4_000L;
    private static final int MAX_CONTROL_COMMAND_CHARS = 16_384;
    private static final int MAX_CONTROL_RESULT_CHARS = 65_536;
    private static final Set<String> ALLOWED_CONTROL_SUBACTIONS = Set.of(
        "snapshot", "click", "fill", "select", "scroll", "follow", "guide"
    );
    private static final Set<String> HANDOFF_CODES = Set.of(
        "NeedsPrivateSignIn",
        "NeedsMFA",
        "NeedsCaptcha",
        "NeedsFileUpload",
        "NeedsCommitApproval",
        "NeedsUntrustedOriginApproval",
        "NeedsUserDisambiguation"
    );

    /** Structured reply returned by {@code IAlphaBrowserPageSource.controlPage}. */
    record PageControlResult(boolean ok, JSONObject data, String handoff, String errorCode, String message) {}

    /** Active non-sensitive native Browser page visit bound via AlphaContextRegistryService. */
    record LivePageVisit(IAlphaBrowserPageSource source, String tabId, String revision) {}

    private final Context context;
    private final BooleanSupplier session;
    private final IAlphaBrowserPageSource source;
    private final String ticket = UUID.randomUUID().toString();
    private final AtomicBoolean submitted = new AtomicBoolean();

    private AlphaBrowserTabs(Context context, BooleanSupplier session, IAlphaBrowserPageSource source) {
        this.context = context;
        this.session = session;
        this.source = source;
    }

    static BrowserTurn bind(Context context, AlphaAgentService.Session owner, BooleanSupplier session,
        AlphaOverlayChatClient.ScreenSnapshot screen, AlphaFilesReply.Mode mode, String prompt) {
        var source = AlphaContextRegistryService.currentBrowserSource();
        if (source == null || !session.getAsBoolean() || !AlphaOverlayChatClient.sameBrowserPage(screen,
            AlphaContextRegistryService.currentActiveContextJson())) return null;
        var visit = new AlphaBrowserTabs(context, session, source);
        var page = screen.browserPage;
        var outcome = visit.exchange(false, "ready", (deadline, reply) ->
            source.bindTabs(owner.ownerScope(), owner.epoch(), deadline, visit.ticket, page.tabId(), page.revision(), reply));
        return outcome == ExecutionOutcome.APPLIED ? new BrowserTurn(owner.epoch(), mode, prompt, visit::action) : null;
    }

    private BoundAction action(BrowserTabOperation operation) {
        return new BoundAction() {
            private ExecutionOutcome send(boolean commit) {
                return exchange(commit, commit ? operation.type() : "ready", (deadline, reply) ->
                    source.changeTab(deadline, ticket, operation.type(), operation.target(), operation.privateTab(), commit, reply));
            }

            public boolean current() {
                return !submitted.get() && send(false) == ExecutionOutcome.APPLIED;
            }

            public ExecutionOutcome execute() {
                return submitted.compareAndSet(false, true) ? send(true) : ExecutionOutcome.UNAVAILABLE;
            }
        };
    }

    private boolean current() {
        var active = AlphaContextRegistryService.currentBrowserSource();
        return active != null && source.asBinder().equals(active.asBinder()) && session.getAsBoolean();
    }

    @FunctionalInterface
    private interface Request {
        void send(long deadline, IAlphaActionCallback reply) throws android.os.RemoteException;
    }

    private ExecutionOutcome exchange(boolean commit, String expected, Request request) {
        if (Looper.myLooper() == Looper.getMainLooper() || !current()) return ExecutionOutcome.UNAVAILABLE;
        var reply = new CompletableFuture<ExecutionOutcome>();
        long timeout = commit ? 1_500L : 500L;
        try {
            request.send(SystemClock.elapsedRealtime() + timeout, new IAlphaActionCallback.Stub() {
                @Override public void onResult(String id, boolean ok, String result, String error) {
                    if (!ticket.equals(id) || !AlphaCameraCaptureHandoff.signedOnlyPackage(context, Binder.getCallingUid(),
                        AlphaIpcContract.NATIVE_BROWSER_PACKAGE)) return;
                    if (ok && error == null && expected.equals(result)) reply.complete(ExecutionOutcome.APPLIED);
                    else if (!ok && result == null && "RouteRefused".equals(error)) reply.complete(ExecutionOutcome.UNAVAILABLE);
                    else reply.complete(ExecutionOutcome.UNKNOWN);
                }
            });
            var outcome = reply.get(timeout, TimeUnit.MILLISECONDS);
            if (commit) return session.getAsBoolean() ? outcome : ExecutionOutcome.UNKNOWN;
            return current() ? outcome : ExecutionOutcome.UNAVAILABLE;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (android.os.RemoteException | java.util.concurrent.TimeoutException
            | java.util.concurrent.ExecutionException | RuntimeException unavailable) {
            return commit ? ExecutionOutcome.UNKNOWN : ExecutionOutcome.UNAVAILABLE;
        }
        return commit ? ExecutionOutcome.UNKNOWN : ExecutionOutcome.UNAVAILABLE;
    }

    /** Create a {@link AlphaUiControlExecutor.BrowserDomBridge} bound to the current resident owner session. */
    static AlphaUiControlExecutor.BrowserDomBridge createDomBridge(
        Context context, AlphaAgentService.Session owner, BooleanSupplier session
    ) {
        return new AlphaUiControlExecutor.BrowserDomBridge() {
            @Override public boolean isAvailable() {
                return session != null && session.getAsBoolean() && currentBrowserPageVisit() != null;
            }

            @Override public ControlReply controlPage(JSONObject command) {
                LivePageVisit visit = currentBrowserPageVisit();
                if (visit == null) {
                    return new ControlReply(false, null, null, "UNAVAILABLE", "No non-sensitive Browser page is active.");
                }
                PageControlResult result = AlphaBrowserTabs.controlPage(
                    context, owner, session, visit.source(), visit.tabId(), visit.revision(),
                    command, DEFAULT_CONTROL_TIMEOUT_MS
                );
                return new ControlReply(result.ok(), result.data(), result.handoff(), result.errorCode(), result.message());
            }
        };
    }

    /** Resolve the currently foregrounded non-sensitive native Browser tab and its live Binder source. */
    static LivePageVisit currentBrowserPageVisit() {
        IAlphaBrowserPageSource source = AlphaContextRegistryService.currentBrowserSource();
        if (source == null || !source.asBinder().isBinderAlive()) return null;
        String contextJson = AlphaContextRegistryService.currentActiveContextJson();
        return parseLivePageVisit(source, contextJson);
    }

    static LivePageVisit parseLivePageVisit(IAlphaBrowserPageSource source, String activeContextJson) {
        if (source == null || activeContextJson == null || activeContextJson.isBlank()) return null;
        try {
            JSONObject envelope = new JSONObject(activeContextJson);
            if (!AlphaIpcContract.NATIVE_BROWSER_PACKAGE.equals(envelope.optString("packageName", ""))) return null;
            if (envelope.optBoolean("sensitive", true)) return null;
            JSONObject snapshot = envelope.optJSONObject("snapshot");
            if (snapshot == null) snapshot = envelope;
            if (!"page".equals(snapshot.optString("screen", ""))
                || (snapshot.has("sensitive") && !Boolean.FALSE.equals(snapshot.opt("sensitive")))) {
                return null;
            }
            JSONObject page = snapshot.optJSONObject("browserPage");
            if (page == null) return null;
            String tabId = page.optString("tabId", "").trim();
            String revision = page.optString("revision", "").trim();
            if (tabId.isEmpty() || revision.isEmpty()) return null;
            return new LivePageVisit(source, tabId, revision);
        } catch (JSONException malformed) {
            return null;
        }
    }

    /**
     * Invoke {@code IAlphaBrowserPageSource.controlPage} with strict caller/session validation,
     * allowlisted subactions, bounded timeout, and structured HITL handoff parsing.
     */
    static PageControlResult controlPage(
        Context context,
        AlphaAgentService.Session owner,
        BooleanSupplier session,
        IAlphaBrowserPageSource source,
        String tabId,
        String revision,
        JSONObject command,
        long timeoutMs
    ) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return new PageControlResult(false, null, null, "UNAVAILABLE", "controlPage cannot run on main thread");
        }
        if (context == null || owner == null || owner.ownerScope() == null || owner.ownerScope().isBlank()
            || session == null || !session.getAsBoolean()
            || source == null || !source.asBinder().isBinderAlive()) {
            return new PageControlResult(false, null, null, "UNAVAILABLE", "Browser page source is unavailable");
        }
        if (tabId == null || tabId.isBlank() || revision == null || revision.isBlank() || command == null) {
            return new PageControlResult(false, null, null, "INVALID_REQUEST", "Invalid browser page target");
        }
        JSONObject sanitized = sanitizeControlCommand(command);
        if (sanitized == null) {
            return new PageControlResult(false, null, null, "INVALID_REQUEST", "Disallowed browser page command");
        }
        String wireCommand = sanitized.toString();
        if (wireCommand.length() > MAX_CONTROL_COMMAND_CHARS) {
            return new PageControlResult(false, null, null, "INVALID_REQUEST", "Browser page command exceeds size limit");
        }
        long boundedTimeout = Math.max(MIN_CONTROL_TIMEOUT_MS, Math.min(MAX_CONTROL_TIMEOUT_MS, timeoutMs));
        long deadlineMs = SystemClock.elapsedRealtime() + boundedTimeout;
        String ticket = UUID.randomUUID().toString();
        CompletableFuture<PageControlResult> future = new CompletableFuture<>();
        try {
            source.controlPage(
                owner.ownerScope(),
                owner.epoch(),
                deadlineMs,
                ticket,
                tabId.trim(),
                revision.trim(),
                wireCommand,
                new IAlphaActionCallback.Stub() {
                    @Override public void onResult(String id, boolean ok, String result, String error) {
                        if (!ticket.equals(id) || !AlphaCameraCaptureHandoff.signedOnlyPackage(
                            context, Binder.getCallingUid(), AlphaIpcContract.NATIVE_BROWSER_PACKAGE
                        )) {
                            return;
                        }
                        future.complete(parseControlCallback(ok, result, error));
                    }
                }
            );
            PageControlResult reply = future.get(boundedTimeout, TimeUnit.MILLISECONDS);
            if (!session.getAsBoolean()) {
                return new PageControlResult(false, null, null, "STALE_REF", "Resident session changed");
            }
            return reply;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return new PageControlResult(false, null, null, "UNAVAILABLE", "Interrupted waiting for browser");
        } catch (android.os.RemoteException | java.util.concurrent.TimeoutException
            | java.util.concurrent.ExecutionException | RuntimeException unavailable) {
            return new PageControlResult(false, null, null, "UNAVAILABLE", "Browser page command timed out or failed");
        }
    }

    static JSONObject sanitizeControlCommand(JSONObject raw) {
        if (raw == null) return null;
        String subaction = raw.optString("subaction", "").trim();
        if (!ALLOWED_CONTROL_SUBACTIONS.contains(subaction)) return null;
        try {
            JSONObject clean = new JSONObject(raw.toString());
            clean.put("subaction", subaction);
            // Origin authority, commit grants, and deadlines belong exclusively to the native Browser host.
            clean.remove("taskPolicy");
            clean.remove("commitGrant");
            clean.remove("answerBy");
            return clean;
        } catch (JSONException malformed) {
            return null;
        }
    }

    private static String optNonNullString(JSONObject obj, String key, String fallback) {
        if (obj == null || !obj.has(key) || obj.isNull(key)) return fallback;
        Object raw = obj.opt(key);
        if (raw == null || raw == JSONObject.NULL) return fallback;
        return raw.toString();
    }

    static PageControlResult parseControlCallback(boolean ok, String result, String error) {
        JSONObject parsed = null;
        if (result != null && !result.isBlank() && result.length() <= MAX_CONTROL_RESULT_CHARS) {
            try {
                parsed = new JSONObject(result);
            } catch (JSONException ignored) {
                parsed = null;
            }
        }
        String handoff = extractHandoff(parsed, error);
        if (handoff != null) {
            String message = optNonNullString(parsed, "message", null);
            return new PageControlResult(false, parsed, handoff, handoff, message);
        }
        if (ok) {
            if (parsed == null) {
                return new PageControlResult(false, null, null, "UNAVAILABLE", "Malformed browser page result");
            }
            JSONObject nestedError = parsed.optJSONObject("error");
            if (nestedError != null) {
                String kind = optNonNullString(nestedError, "kind", "UNAVAILABLE").trim();
                String msg = optNonNullString(nestedError, "message", null);
                String nestedHandoff = HANDOFF_CODES.contains(kind) ? kind : null;
                return new PageControlResult(false, parsed, nestedHandoff, kind.isEmpty() ? "UNAVAILABLE" : kind, msg);
            }
            return new PageControlResult(true, parsed, null, null, null);
        }
        String code = error == null || error.isBlank() ? "UNAVAILABLE" : error.trim();
        String msg = optNonNullString(parsed, "message", null);
        return new PageControlResult(false, parsed, null, code, msg);
    }

    private static String extractHandoff(JSONObject parsed, String error) {
        if (error != null && HANDOFF_CODES.contains(error.trim())) {
            return error.trim();
        }
        if (parsed == null) return null;
        String top = optNonNullString(parsed, "handoff", "").trim();
        if (HANDOFF_CODES.contains(top)) return top;
        JSONObject inner = parsed.optJSONObject("result");
        if (inner != null) {
            String nested = optNonNullString(inner, "handoff", "").trim();
            if (HANDOFF_CODES.contains(nested)) return nested;
        }
        return null;
    }
}
