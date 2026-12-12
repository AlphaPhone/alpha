// spec/app/assistant/entry.md, "Story: Summon my assistant from anywhere on the phone"
package ai.alphacompute.ipc;

import android.content.Intent;

public final class AlphaAppAsk {
    public static final long MAX_AGE_MS = 5_000L;
    public static final String REQUESTED_AT = "requested_elapsed_ms";

    private AlphaAppAsk() {}

    public static boolean requiresOwner(Intent request) {
        return "ai.alphacompute.native.inbox".equals(request.getStringExtra("assist_package"))
            || request.hasExtra(AlphaIpcContract.EXTRA_OWNER_SCOPE)
            || request.hasExtra(AlphaIpcContract.EXTRA_OWNER_EPOCH);
    }

    public static boolean matchesOwner(Intent request, String scope, long epoch, long now) {
        long requested = request.getLongExtra(REQUESTED_AT, -1L);
        return requested >= 0L && requested <= now && now - requested <= MAX_AGE_MS
            && scope != null && !scope.isEmpty() && scope.equals(request.getStringExtra(AlphaIpcContract.EXTRA_OWNER_SCOPE))
            && epoch > 0L && epoch == request.getLongExtra(AlphaIpcContract.EXTRA_OWNER_EPOCH, 0L);
    }
}
