// spec/app/assistant/composer.md, "Story: Write in the conversation showing"
package ai.alphacompute.alphaphone.overlay;

import ai.alphacompute.alphaphone.AlphaAgentService;
import ai.alphacompute.alphaphone.AlphaAssistantDraftPlugin;
import android.content.Context;
import android.util.Log;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import org.json.JSONObject;

final class AlphaOverlayDraftStore {
    record Slot(AlphaAgentService.Session owner, String conversation, String room) {}

    static final class Copy {
        final Slot slot;
        private String expected;
        private long revision;
        private boolean conflicted;

        private Copy(Slot slot) {
            this.slot = slot;
        }
    }

    interface Access {
        JSONObject request(Slot slot, boolean writing, String expected, String next) throws Exception;
    }

    private static final long MAX_REVISION = 9_007_199_254_740_991L;
    private static final Executor SERIAL = new ThreadPoolExecutor(0, 1, 30L, TimeUnit.SECONDS,
        new ArrayBlockingQueue<>(32), task -> {
            Thread thread = new Thread(task, "AlphaOverlayDrafts");
            thread.setDaemon(true);
            return thread;
        });
    private final Executor worker;
    private final Access access;

    AlphaOverlayDraftStore(Context app, AlphaOverlayChatClient client) {
        this(SERIAL, (slot, writing, expected, next) -> {
            var owner = slot.owner();
            if (!owner.equals(AlphaAgentService.servingSession(app)) || !AlphaAgentService.hasCloudCredentials(app)) return null;
            JSONObject identity = client.readResidentObject(owner.epoch(), AlphaHeadlessDeviceActionClient.ROUTE_CAPABILITIES);
            if (identity == null || identity.optInt("protocol") != 1
                || !(identity.opt("identityId") instanceof String user) || user.isBlank()
                || !(identity.opt("agentId") instanceof String agent) || agent.isBlank()) return null;
            JSONObject address = new JSONObject().put("epoch", owner.epoch()).put("owner", user).put("agent", agent);
            if (!slot.conversation().isEmpty()) address.put("conversation", slot.conversation()).put("room", slot.room());
            if (expected != null) address.put("expected", expected);
            if (next != null) address.put("next", next);
            if (!owner.equals(AlphaAgentService.servingSession(app))) return null;
            JSONObject result = AlphaAssistantDraftPlugin.execute(app, address, writing);
            return owner.equals(AlphaAgentService.servingSession(app)) ? result : null;
        });
    }

    AlphaOverlayDraftStore(Executor serial, Access access) {
        this.worker = serial;
        this.access = access;
    }

    private void enqueue(Runnable task) {
        try {
            worker.execute(task);
        } catch (RejectedExecutionException overloaded) {
            Log.w("AlphaOverlayDrafts", "Secure draft queue busy");
        }
    }

    void read(Slot slot, BiConsumer<Copy, String> deliver) {
        enqueue(() -> {
            Copy copy = new Copy(slot);
            String text;
            try {
                JSONObject result = access.request(slot, false, null, null);
                if (result == null || !"read".equals(result.optString("status"))
                    || !(result.opt("raw") instanceof String raw)) return;
                JSONObject row = new JSONObject(raw);
                Object revision = row.opt("revision");
                if (row.length() != 3 || !(revision instanceof Integer || revision instanceof Long)
                    || row.getLong("revision") < 1 || row.getLong("revision") > MAX_REVISION
                    || !Boolean.FALSE.equals(row.opt("sending")) || !(row.opt("text") instanceof String value)
                    || value.isEmpty()) return;
                text = value;
                copy.expected = raw;
                copy.revision = row.getLong("revision");
            } catch (Exception unavailable) {
                return;
            }
            deliver.accept(copy, text);
        });
    }

    Copy save(Slot slot, Copy previous, String text) {
        Copy copy = previous != null && slot.equals(previous.slot) ? previous : new Copy(slot);
        enqueue(() -> exchange(copy, text));
        return copy;
    }

    void remove(Copy copy) {
        if (copy != null) enqueue(() -> exchange(copy, null));
    }

    private void exchange(Copy copy, String text) {
        if (copy.conflicted || (text == null && copy.expected == null)) return;
        try {
            if (text != null && copy.revision >= MAX_REVISION) return;
            String next = text == null ? null : new JSONObject().put("revision", copy.revision + 1)
                .put("text", text).put("sending", false).toString();
            JSONObject result = access.request(copy.slot, true, copy.expected, next);
            if (result != null && "landed".equals(result.optString("status"))) {
                copy.expected = next;
                copy.revision++;
            } else if (result != null && "conflict".equals(result.optString("status"))) {
                copy.conflicted = true;
            }
        } catch (Exception unavailable) {
            Log.w("AlphaOverlayDrafts", "Secure draft storage unavailable");
        }
    }
}
