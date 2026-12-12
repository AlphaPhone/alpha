package ai.alphacompute.alphaphone.overlay;

import ai.alphacompute.alphaphone.AlphaAgentService;
import ai.alphacompute.alphaphone.AlphaHeadlessViewOpenHandler.ActionOpenReceipt;
import ai.alphacompute.alphaphone.ipc.AlphaContextRegistryService;
import ai.alphacompute.alphaphone.overlay.AlphaHeadlessDeviceActionClient.DeviceOperation;
import ai.alphacompute.alphaphone.overlay.AlphaHeadlessDeviceActionClient.ExecutionOutcome;
import ai.alphacompute.alphaphone.overlay.AlphaHeadlessDeviceActionClient.FilesAction;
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
    private final AtomicBoolean submitted = new AtomicBoolean();

    private AlphaFilesAction(AlphaAgentService.Session owner, BooleanSupplier session, IAlphaFilesActionSource source, String action) {
        this.owner = owner;
        this.session = session;
        this.source = source;
        this.action = action;
    }

    static FilesAction prepareListing(AlphaAgentService.Session owner, DeviceOperation op, BooleanSupplier session) {
        var source = AlphaContextRegistryService.currentFilesSource();
        if (source == null || !session.getAsBoolean()) return null;
        var pending = new AlphaFilesAction(owner, session, source, op instanceof FilesOpenOperation ? "open" : "mkdir");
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
        long deadline = SystemClock.elapsedRealtime() + TIMEOUT_MS;
        try {
            if (preparation instanceof FilesOpenOperation open) {
                source.prepare(owner.ownerScope(), owner.epoch(), deadline, ticket, open.path(), null,
                    open.shown() == null ? 0 : open.shown(), reply);
            } else if (preparation instanceof FilesFolderCreateOperation folder) {
                source.prepare(owner.ownerScope(), owner.epoch(), deadline, ticket, folder.parent(), folder.name(), 0, reply);
            } else if (commit) {
                source.commit(owner.ownerScope(), owner.epoch(), deadline, ticket, reply);
            } else {
                source.verify(owner.ownerScope(), owner.epoch(), deadline, ticket, reply);
            }
            var receipt = answer.get(TIMEOUT_MS, TimeUnit.MILLISECONDS);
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
