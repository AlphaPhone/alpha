// spec/app/assistant/composer.md, "Story: Write in the conversation showing"
package ai.alphacompute.alphaphone.overlay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import ai.alphacompute.alphaphone.AlphaAgentService;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, application = android.app.Application.class)
public final class AlphaOverlayDraftStoreTest {
    private static final AlphaAgentService.Session OWNER = new AlphaAgentService.Session(7, "current");
    private static final AlphaOverlayDraftStore.Slot SLOT = new AlphaOverlayDraftStore.Slot(OWNER, "chat", "room");

    private static final class Slots implements AlphaOverlayDraftStore.Access {
        final Map<AlphaOverlayDraftStore.Slot, String> rows = new HashMap<>();
        AlphaAgentService.Session active = OWNER;

        @Override public JSONObject request(AlphaOverlayDraftStore.Slot slot, boolean writing, String expected, String next)
            throws Exception {
            if (!slot.owner().equals(active)) return null;
            String current = rows.get(slot);
            if (!writing) return new JSONObject().put("status", "read").put("raw", current);
            if (!Objects.equals(expected, current)) return new JSONObject().put("status", "conflict");
            if (next == null) rows.remove(slot);
            else rows.put(slot, next);
            return new JSONObject().put("status", "landed");
        }
    }

    @Test public void recreationReadsOnlyTheExactDraftAndOnlyThatRevisionCanBeReplacedOrDeleted() throws Exception {
        var slots = new Slots();
        var source = new AlphaOverlayDraftStore(Runnable::run, slots);
        source.save(SLOT, null, "  leave whitespace  ");
        var restored = new AlphaOverlayDraftStore(Runnable::run, slots);
        var found = new ArrayList<String>();
        var opened = new AtomicReference<AlphaOverlayDraftStore.Copy>();
        restored.read(new AlphaOverlayDraftStore.Slot(OWNER, "chat", "different"), (copy, text) -> found.add(text));
        restored.read(SLOT, (copy, text) -> {
            found.add(text);
            opened.set(copy);
        });
        assertEquals(List.of("  leave whitespace  "), found);
        restored.save(SLOT, opened.get(), "second");
        var row = new JSONObject(slots.rows.get(SLOT));
        assertEquals("second", row.getString("text"));
        assertEquals(2, row.getLong("revision"));
        assertFalse(row.getBoolean("sending"));
        restored.remove(opened.get());
        assertTrue(slots.rows.isEmpty());
    }

    @Test public void anExternalEditWinsAgainstALateUpdateOrClear() throws Exception {
        var slots = new Slots();
        var store = new AlphaOverlayDraftStore(Runnable::run, slots);
        var copy = store.save(SLOT, null, "earlier");
        String newer = new JSONObject().put("revision", 2).put("sending", false).put("text", "later").toString();
        slots.rows.put(SLOT, newer);
        store.save(SLOT, copy, "old editor");
        store.remove(copy);
        store.save(SLOT, null, "fresh editor");
        assertEquals(newer, slots.rows.get(SLOT));
    }

    @Test public void unreadableOrSendingDraftNeverOpensAsAnUnsentMessage() throws Exception {
        var slots = new Slots();
        var store = new AlphaOverlayDraftStore(Runnable::run, slots);
        var opened = new AtomicReference<String>();
        for (String raw : List.of("malformed", "{}", new JSONObject().put("revision", 1)
                .put("text", "sent").put("sending", true).toString(), new JSONObject().put("revision", 0)
                .put("text", "corrupt").put("sending", false).toString())) {
            slots.rows.put(SLOT, raw);
            store.read(SLOT, (copy, text) -> opened.set(text));
            assertNull(opened.get());
            assertEquals(raw, slots.rows.get(SLOT));
        }
    }

    @Test public void delayedSavesAndDeletesDoNotLandInAReplacementSession() {
        var slots = new Slots();
        var queue = new ArrayDeque<Runnable>();
        var store = new AlphaOverlayDraftStore(queue::addLast, slots);
        var copy = store.save(SLOT, null, "queued");
        assertTrue(slots.rows.isEmpty());
        queue.removeFirst().run();
        String original = slots.rows.get(SLOT);
        store.save(SLOT, copy, "replaced");
        store.remove(copy);
        slots.active = new AlphaAgentService.Session(8, "current");
        while (!queue.isEmpty()) queue.removeFirst().run();
        assertEquals(original, slots.rows.get(SLOT));
    }
}
