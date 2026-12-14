package ai.alphacompute.alphaphone.overlay;

import ai.alphacompute.alphaphone.AlphaAgentService;
import ai.alphacompute.alphaphone.ipc.AlphaContextRegistryService;
import ai.alphacompute.alphaphone.overlay.AlphaHeadlessDeviceActionClient.BoundAction;
import ai.alphacompute.alphaphone.overlay.AlphaHeadlessDeviceActionClient.BrowserTabOperation;
import ai.alphacompute.alphaphone.overlay.AlphaHeadlessDeviceActionClient.BrowserTurn;
import ai.alphacompute.alphaphone.overlay.AlphaHeadlessDeviceActionClient.ExecutionOutcome;
import ai.alphacompute.ipc.AlphaCameraCaptureHandoff;
import ai.alphacompute.ipc.AlphaIpcContract;
import ai.alphacompute.ipc.IAlphaActionCallback;
import ai.alphacompute.ipc.IAlphaBrowserPageSource;
import android.content.Context;
import android.os.Binder;
import android.os.Looper;
import android.os.SystemClock;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

// spec/app/browser/index.md, "Story: Let the agent open a page"
/** A single command on a live Browser visit. Browser alone holds the tabs and matches the requested one. */
final class AlphaBrowserTabs {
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
}
