package ai.alphacompute.alphaphone.overlay;

import ai.alphacompute.alphaphone.AlphaAgentService;
import ai.alphacompute.alphaphone.AlphaHeadlessViewOpenHandler.ActionOpenReceipt;
import ai.alphacompute.alphaphone.ipc.AlphaContextRegistryService;
import ai.alphacompute.alphaphone.overlay.AlphaHeadlessDeviceActionClient.DeviceOperation;
import ai.alphacompute.alphaphone.overlay.AlphaHeadlessDeviceActionClient.ExecutionOutcome;
import ai.alphacompute.alphaphone.overlay.AlphaHeadlessDeviceActionClient.FilesAction;
import ai.alphacompute.alphaphone.overlay.AlphaHeadlessDeviceActionClient.FilesFilterOperation;
import ai.alphacompute.alphaphone.overlay.AlphaHeadlessDeviceActionClient.FilesFolderCreateOperation;
import ai.alphacompute.alphaphone.overlay.AlphaHeadlessDeviceActionClient.FilesOpenOperation;
import ai.alphacompute.ipc.IAlphaActionCallback;
import ai.alphacompute.ipc.IAlphaFilesActionSource;
import android.os.Looper;
import android.os.SystemClock;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

/** A position and a write both require the same live listing, including while owner review is pending. */
final class AlphaFilesAction implements FilesAction {
    private static final long TIMEOUT_MS = 5_000;
    private final AlphaAgentService.Session owner;
    private final BooleanSupplier session;
    private final IAlphaFilesActionSource source;
    private final String ticket = UUID.randomUUID().toString();
    private final String action;
    private final String visit;
    private final AtomicBoolean submitted = new AtomicBoolean();

    private AlphaFilesAction(AlphaAgentService.Session owner, BooleanSupplier session, IAlphaFilesActionSource source,
        String action, String visit) {
        this.owner = owner;
        this.session = session;
        this.source = source;
        this.action = action;
        this.visit = visit;
    }

    static AlphaFilesAction bindFrame(AlphaAgentService.Session owner, BooleanSupplier session) {
        var source = AlphaContextRegistryService.currentFilesSource();
        if (owner == null || source == null || !session.getAsBoolean()) return null;
        var frame = new AlphaFilesAction(owner, session, source, "bind", null);
        return frame.request(null, false) == ExecutionOutcome.APPLIED ? frame : null;
    }

    FilesAction prepareBound(DeviceOperation op) {
        if (!"bind".equals(action) || !live() || !submitted.compareAndSet(false, true)) return null;
        String next = op instanceof FilesOpenOperation ? "open" : op instanceof FilesFilterOperation ? "filter" : null;
        if (next == null) return null;
        var prepared = new AlphaFilesAction(owner, session, source, next, ticket);
        return prepared.request(op, false) == ExecutionOutcome.APPLIED ? prepared : null;
    }

    static FilesAction prepareListing(AlphaAgentService.Session owner, DeviceOperation op, BooleanSupplier session) {
        var source = AlphaContextRegistryService.currentFilesSource();
        if (source == null || !session.getAsBoolean()) return null;
        var pending = new AlphaFilesAction(owner, session, source, op instanceof FilesOpenOperation ? "open" : "mkdir", null);
        return pending.request(op, false) == ExecutionOutcome.APPLIED ? pending : null;
    }

    private boolean live() {
        var registered = AlphaContextRegistryService.currentFilesSource();
        return registered != null && source.asBinder().equals(registered.asBinder()) && session.getAsBoolean();
    }

    @Override public boolean current() {
        return !submitted.get() && live() && request(null, false) == ExecutionOutcome.APPLIED;
    }

    @Override public ExecutionOutcome execute() {
        if (!submitted.compareAndSet(false, true) || !live()) return ExecutionOutcome.UNAVAILABLE;
        return request(null, true);
    }

    private ExecutionOutcome request(DeviceOperation preparation, boolean commit) {
        if (Looper.myLooper() == Looper.getMainLooper()) return ExecutionOutcome.UNAVAILABLE;
        CompletableFuture<ActionOpenReceipt> answer = new CompletableFuture<>();
        var reply = new IAlphaActionCallback.Stub() {
            @Override public void onResult(String id, boolean ok, String result, String error) {
                if (ticket.equals(id)) answer.complete(new ActionOpenReceipt(ok, result, error));
            }
        };
        long timeout = "bind".equals(action) ? 500L : TIMEOUT_MS;
        long deadline = SystemClock.elapsedRealtime() + timeout;
        try {
            if ("bind".equals(action)) {
                source.bindFrame(owner.ownerScope(), owner.epoch(), deadline, ticket, reply);
            } else if (visit != null && preparation instanceof FilesOpenOperation open) {
                source.prepareBound(owner.ownerScope(), owner.epoch(), deadline, ticket, visit, open.path(),
                    open.shown() == null ? 0 : open.shown(), null, reply);
            } else if (visit != null && preparation instanceof FilesFilterOperation filter) {
                String uri = AlphaHeadlessDeviceActionClient.buildFilesFilterUri(filter);
                if (uri == null) return ExecutionOutcome.UNAVAILABLE;
                source.prepareBound(owner.ownerScope(), owner.epoch(), deadline, ticket, visit, null, 0, uri, reply);
            } else if (preparation instanceof FilesOpenOperation open) {
                source.prepare(owner.ownerScope(), owner.epoch(), deadline, ticket, open.path(), null,
                    open.shown() == null ? 0 : open.shown(), reply);
            } else if (preparation instanceof FilesFolderCreateOperation folder) {
                source.prepare(owner.ownerScope(), owner.epoch(), deadline, ticket, folder.parent(), folder.name(), 0, reply);
            } else if (commit) {
                source.commit(owner.ownerScope(), owner.epoch(), deadline, ticket, reply);
            } else {
                source.verify(owner.ownerScope(), owner.epoch(), deadline, ticket, reply);
            }
            var receipt = answer.get(timeout, TimeUnit.MILLISECONDS);
            if (commit) return session.getAsBoolean() ? outcome(action, receipt) : ExecutionOutcome.UNKNOWN;
            return live() ? outcome("ready", receipt) : ExecutionOutcome.UNAVAILABLE;
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        } catch (Exception unavailable) {
            return commit ? ExecutionOutcome.UNKNOWN : ExecutionOutcome.UNAVAILABLE;
        }
        return commit ? ExecutionOutcome.UNKNOWN : ExecutionOutcome.UNAVAILABLE;
    }

    static ExecutionOutcome outcome(String action, ActionOpenReceipt receipt) {
        if (receipt == null) return ExecutionOutcome.UNAVAILABLE;
        if (receipt.switched() && receipt.errorCode() == null
            && ("{\"view\":\"files\",\"action\":\"" + action + "\"}").equals(receipt.resultJson())) {
            return ExecutionOutcome.APPLIED;
        }
        if (!receipt.switched() && receipt.errorCode() != null) {
            return switch (receipt.errorCode()) {
                case "RouteRefused", "Unauthorized", "NotFound", "NotReady", "TooLarge" -> ExecutionOutcome.UNAVAILABLE;
                default -> ExecutionOutcome.UNKNOWN;
            };
        }
        return ExecutionOutcome.UNKNOWN;
    }
}
