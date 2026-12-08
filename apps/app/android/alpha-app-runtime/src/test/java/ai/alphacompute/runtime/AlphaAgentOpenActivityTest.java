package ai.alphacompute.runtime;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import ai.alphacompute.ipc.AlphaIpcContract;
import ai.alphacompute.ipc.IAlphaActionCallback;
import android.os.IBinder;
import java.util.ArrayList;
import java.util.List;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

public final class AlphaAgentOpenActivityTest {
    private static final class RecordingCallback implements IAlphaActionCallback {
        final List<String> results = new ArrayList<>();

        @Override public void onResult(String claimId, boolean switched, String resultJson, String errorCode) {
            results.add(claimId + ":" + switched + ":" + errorCode);
        }

        @Override public IBinder asBinder() {
            return null;
        }
    }

    @Before public void setUp() {
        AlphaAgentOpenActivity.clearPendingForTest();
    }

    @After public void tearDown() {
        AlphaAgentOpenActivity.clearPendingForTest();
    }

    @Test public void handoffIsConsumedOnceWithinTtlAndExpiresWithCallbackError() {
        RecordingCallback activeCb = new RecordingCallback();
        String token = AlphaAgentOpenActivity.storeHandoffAt(
            new AlphaAgentOpenActivity.VerifiedOpen("alpha://notes/1", "claim-1", 1, "n1", "{}", activeCb),
            1_000L
        );
        AlphaAgentOpenActivity.VerifiedOpen consumed = AlphaAgentOpenActivity.consumeHandoffAt(token, 1_500L);
        assertNotNull(consumed);
        assertEquals("claim-1", consumed.claimId());
        assertNull(AlphaAgentOpenActivity.consumeHandoffAt(token, 1_600L));
        assertEquals(0, activeCb.results.size());

        RecordingCallback staleCb = new RecordingCallback();
        String expiredToken = AlphaAgentOpenActivity.storeHandoffAt(
            new AlphaAgentOpenActivity.VerifiedOpen("alpha://notes/2", "claim-2", 2, "n2", "{}", staleCb),
            2_000L
        );
        assertNull(AlphaAgentOpenActivity.consumeHandoffAt(expiredToken, 2_000L + AlphaAgentOpenActivity.HANDOFF_TTL_MS + 1L));
        assertEquals(List.of("claim-2:false:" + AlphaIpcContract.FAIL_BROKEN), staleCb.results);
    }

    @Test public void handoffQueueBoundsSizeAndNotifiesEvictedOldestEntry() {
        RecordingCallback firstCb = new RecordingCallback();
        String firstToken = AlphaAgentOpenActivity.storeHandoffAt(
            new AlphaAgentOpenActivity.VerifiedOpen("alpha://notes/0", "claim-0", 0, "n0", "{}", firstCb),
            10_000L
        );
        String lastToken = null;
        for (int index = 1; index <= AlphaAgentOpenActivity.MAX_PENDING_HANDOFFS; index++) {
            lastToken = AlphaAgentOpenActivity.storeHandoffAt(
                new AlphaAgentOpenActivity.VerifiedOpen("alpha://notes/" + index, "claim-" + index, index, "n" + index, "{}", null),
                10_000L + index
            );
        }
        assertEquals(List.of("claim-0:false:" + AlphaIpcContract.FAIL_BROKEN), firstCb.results);
        assertNull(AlphaAgentOpenActivity.consumeHandoffAt(firstToken, 10_500L));
        AlphaAgentOpenActivity.VerifiedOpen newest = AlphaAgentOpenActivity.consumeHandoffAt(lastToken, 10_500L);
        assertNotNull(newest);
        assertEquals("claim-" + AlphaAgentOpenActivity.MAX_PENDING_HANDOFFS, newest.claimId());
    }
}
