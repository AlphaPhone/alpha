// spec/agent/index.md, "A suite app accepts status only from its current subscription"
package ai.alphacompute.runtime;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import ai.alphacompute.ipc.IAlphaAgentBroker;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;

public final class AgentStatusSubscriptionTest {
    private final AtomicReference<IAlphaAgentBroker> connected = new AtomicReference<>();
    private final AgentStatusSubscription status = new AgentStatusSubscription(connected::get);
    private final List<String> removed = new ArrayList<>();

    private IAlphaAgentBroker connect(String name) {
        var type = IAlphaAgentBroker.class;
        var broker = (IAlphaAgentBroker) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
            (proxy, method, args) -> {
                assertFalse(Thread.holdsLock(status));
                assertEquals("unsubscribeEvents", method.getName());
                removed.add(name + args[0]);
                return null;
            });
        connected.set(broker);
        return broker;
    }

    @Test public void lateRegistrationReleasesOnlyTheOriginalBrokerAndId() {
        connect("first");
        var old = status.begin();
        assertNull(status.begin());
        assertTrue(status.accept(old, old.id(), 1));
        var broker = connect("second");
        assertFalse(status.accept(old, old.id(), 2));
        var next = status.begin();
        assertSame(broker, next.broker());
        status.completed(next, true);
        status.completed(old, true);
        status.ended(old, old.id());
        assertEquals(List.of("first" + old.id()), removed);
        assertTrue(status.accept(next, next.id(), 1));
        assertNull(status.begin());
        status.close();
        status.close();
        assertEquals(List.of("first" + old.id(), "second" + next.id()), removed);
    }

    @Test public void aLateEndOnTheSameBrokerCannotRetireANewSubscription() {
        connect("same");
        var old = status.begin();
        status.ended(old, old.id());
        var next = status.begin();
        status.completed(old, true);
        status.completed(next, true);
        status.ended(old, old.id());
        status.ended(next, old.id());
        assertFalse(status.accept(old, old.id(), 9));
        assertFalse(status.accept(next, old.id(), 9));
        assertTrue(status.accept(next, next.id(), 4));
        assertFalse(status.accept(next, next.id(), 4));
        assertFalse(status.accept(next, next.id(), 3));
        assertTrue(status.accept(next, next.id(), 5));
        status.close();
        assertEquals(List.of("same" + old.id(), "same" + next.id()), removed);
    }

    @Test public void closingDuringRegistrationCleansUpAfterItReturns() {
        connect("late");
        var pending = status.begin();
        status.close();
        assertTrue(removed.isEmpty());
        assertFalse(status.accept(pending, pending.id(), 1));
        status.completed(pending, true);
        assertEquals(List.of("late" + pending.id()), removed);
        assertNull(status.begin());
    }

    @Test public void failedRegistrationAndDisconnectPermitAFreshSubscription() {
        var broker = connect("current");
        var failed = status.begin();
        status.completed(failed, false);
        var live = status.begin();
        status.completed(live, true);
        connected.set(null);
        assertNull(status.begin());
        assertEquals(List.of("current" + failed.id(), "current" + live.id()), removed);
        connected.set(broker);
        var fresh = status.begin();
        assertFalse(status.accept(live, live.id(), 2));
        assertTrue(status.accept(fresh, fresh.id(), 1));
        status.completed(fresh, true);
        status.close();
    }
}
