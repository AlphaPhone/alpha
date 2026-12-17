// spec/agent/index.md, "A suite app accepts status only from its current subscription"
package ai.alphacompute.runtime;

import ai.alphacompute.ipc.IAlphaAgentBroker;
import android.os.RemoteException;
import java.util.UUID;
import java.util.function.Supplier;

/** Reserve the subscription before calling Core, which may send its first event immediately. */
final class AgentStatusSubscription implements AutoCloseable {
    record Watch(IAlphaAgentBroker broker, String id) {}

    private final Supplier<IAlphaAgentBroker> connected;
    private Watch active;
    private boolean registered;
    private boolean closed;
    private long seen;

    AgentStatusSubscription(Supplier<IAlphaAgentBroker> connected) {
        this.connected = connected;
    }

    Watch begin() {
        Watch previous;
        Watch next;
        synchronized (this) {
            if (closed) return null;
            var broker = connected.get();
            if (active != null && active.broker() == broker) return null;
            previous = detach();
            next = broker == null ? null : new Watch(broker, "status-" + UUID.randomUUID());
            active = next;
        }
        unsubscribe(previous);
        return next;
    }

    synchronized boolean current(Watch watch) {
        return active == watch && watch.broker() == connected.get();
    }

    synchronized boolean accept(Watch watch, String id, long index) {
        if (!watch.id().equals(id) || index <= seen || !current(watch)) return false;
        seen = index;
        return true;
    }

    synchronized void ended(Watch watch, String id) {
        if (active == watch && watch.id().equals(id)) detach();
    }

    void completed(Watch watch, boolean success) {
        synchronized (this) {
            if (success && current(watch)) {
                registered = true;
                return;
            }
            if (active == watch) detach();
        }
        unsubscribe(watch);
    }

    @Override public void close() {
        Watch previous;
        synchronized (this) {
            closed = true;
            previous = detach();
        }
        unsubscribe(previous);
    }

    /** A registration in flight still belongs to completed(), even when close() wins. */
    private Watch detach() {
        Watch previous = registered ? active : null;
        active = null;
        registered = false;
        seen = 0;
        return previous;
    }

    private static void unsubscribe(Watch watch) {
        if (watch == null) return;
        try {
            watch.broker().unsubscribeEvents(watch.id());
        } catch (RemoteException | SecurityException ignored) {
        }
    }
}
