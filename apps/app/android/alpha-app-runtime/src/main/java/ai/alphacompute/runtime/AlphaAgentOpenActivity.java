package ai.alphacompute.runtime;

import ai.alphacompute.ipc.AlphaCameraCaptureHandoff;
import ai.alphacompute.ipc.AlphaIpcContract;
import ai.alphacompute.ipc.IAlphaActionCallback;
import ai.alphacompute.ipc.IAlphaCameraCaptureSource;
import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.RemoteException;
import android.os.SystemClock;
import android.util.Log;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Signature-permission-guarded entry trampoline for {@link AlphaIpcContract#ACTION_AGENT_OPEN}.
 * Verifies {@code AlphaCore} caller identity and hands verified requests in-process to {@link AlphaBaseActivity}.
 */
public final class AlphaAgentOpenActivity extends Activity {
    private static final String TAG = "AlphaSuiteApp";
    static final String EXTRA_INTERNAL_HANDOFF = "alpha.internal.handoff";
    static final long HANDOFF_TTL_MS = 30_000L;
    static final int MAX_PENDING_HANDOFFS = 32;
    private static final long CAPTURE_ACQUIRE_MS = 4_000L;

    private static final Object PENDING_LOCK = new Object();
    private static final Map<String, PendingEntry> PENDING = new LinkedHashMap<>();

    private record PendingEntry(VerifiedOpen open, long createdAtMs) {}

    /** Process-private verified handoff record consumed once by {@link AlphaBaseActivity}. */
    record VerifiedOpen(
        String uri,
        String claimId,
        int ticket,
        String nonce,
        String payload,
        IAlphaActionCallback callback,
        BorrowedCameraCapture cameraCapture
    ) {
        VerifiedOpen(String uri, String claimId, int ticket, String nonce, String payload, IAlphaActionCallback callback) {
            this(uri, claimId, ticket, nonce, payload, callback, null);
        }
    }

    private Runnable cancelCapture;

    static VerifiedOpen consumeHandoff(String token) {
        return consumeHandoffAt(token, SystemClock.elapsedRealtime());
    }

    static VerifiedOpen consumeHandoffAt(String token, long nowMs) {
        List<VerifiedOpen> expired;
        PendingEntry entry = null;
        synchronized (PENDING_LOCK) {
            expired = collectExpiredLocked(nowMs);
            if (token != null && !token.isEmpty()) {
                entry = PENDING.remove(token);
            }
        }
        notifyRejected(expired, AlphaIpcContract.FAIL_BROKEN);
        if (entry == null) return null;
        if (nowMs - entry.createdAtMs() > HANDOFF_TTL_MS) {
            reject(entry.open(), AlphaIpcContract.FAIL_BROKEN);
            return null;
        }
        return entry.open();
    }

    static String storeHandoffAt(VerifiedOpen open, long nowMs) {
        String token = UUID.randomUUID().toString();
        List<VerifiedOpen> evicted;
        synchronized (PENDING_LOCK) {
            evicted = collectExpiredLocked(nowMs);
            while (PENDING.size() >= MAX_PENDING_HANDOFFS) {
                Iterator<Map.Entry<String, PendingEntry>> it = PENDING.entrySet().iterator();
                if (!it.hasNext()) break;
                Map.Entry<String, PendingEntry> oldest = it.next();
                it.remove();
                evicted.add(oldest.getValue().open());
            }
            PENDING.put(token, new PendingEntry(open, nowMs));
        }
        notifyRejected(evicted, AlphaIpcContract.FAIL_BROKEN);
        return token;
    }

    static void clearPendingForTest() {
        synchronized (PENDING_LOCK) {
            PENDING.clear();
        }
    }

    private static VerifiedOpen removeHandoff(String token) {
        if (token == null || token.isEmpty()) return null;
        synchronized (PENDING_LOCK) {
            PendingEntry removed = PENDING.remove(token);
            return removed == null ? null : removed.open();
        }
    }

    private static List<VerifiedOpen> collectExpiredLocked(long nowMs) {
        List<VerifiedOpen> expired = new ArrayList<>();
        Iterator<Map.Entry<String, PendingEntry>> it = PENDING.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, PendingEntry> entry = it.next();
            if (nowMs - entry.getValue().createdAtMs() > HANDOFF_TTL_MS) {
                it.remove();
                expired.add(entry.getValue().open());
            }
        }
        return expired;
    }

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Intent incoming = getIntent();
        if (incoming != null && AlphaIpcContract.ACTION_AGENT_OPEN.equals(incoming.getAction())
            && AlphaCameraCaptureHandoff.URI.equals(incoming.getDataString())) {
            if (!handleCameraCapture(incoming)) finish();
            return;
        }
        try {
            handleIncoming(incoming);
        } finally {
            finish();
        }
    }

    @Override protected void onDestroy() {
        if (cancelCapture != null) cancelCapture.run();
        super.onDestroy();
    }

    private boolean handleCameraCapture(Intent incoming) {
        Bundle extras = incoming.getExtras();
        String claim = incoming.getStringExtra(AlphaIpcContract.EXTRA_CLAIM_ID);
        String nonce = incoming.getStringExtra(AlphaIpcContract.EXTRA_NONCE);
        IAlphaActionCallback callback = extractCallback(extras);
        String kind = incoming.getStringExtra(AlphaCameraCaptureHandoff.KIND);
        IBinder source = extras == null ? null : extras.getBinder(AlphaCameraCaptureHandoff.SOURCE);
        if (Build.VERSION.SDK_INT < 34 || !AlphaCameraCaptureHandoff.PHOTOS_PACKAGE.equals(getPackageName())
            || !isVerifiedCoreCaller() || !AlphaCameraCaptureHandoff.validClaim(claim) || !claim.equals(nonce)
            || source == null || callback == null || !AlphaCameraCaptureHandoff.validKind(kind)
            || incoming.hasExtra(AlphaIpcContract.EXTRA_PAYLOAD)) {
            notifyCallback(callback, claim, AlphaIpcContract.FAIL_UNAUTHORIZED);
            return false;
        }
        int ticket = incoming.getIntExtra(AlphaIpcContract.EXTRA_TICKET, 0);
        Handler main = new Handler(Looper.getMainLooper());
        Runnable timeout = () -> {
            if (cancelCapture == null) return;
            cancelCapture = null;
            notifyCallback(callback, claim, AlphaIpcContract.FAIL_BROKEN);
            finish();
        };
        cancelCapture = timeout;
        main.postDelayed(timeout, CAPTURE_ACQUIRE_MS);
        Thread worker = new Thread(() -> {
            ParcelFileDescriptor file = null;
            BorrowedCameraCapture capture = null;
            try {
                IAlphaCameraCaptureSource captureSource = IAlphaCameraCaptureSource.Stub.asInterface(source);
                file = captureSource.take(claim);
                capture = BorrowedCameraCapture.inspect(file, captureSource, claim, kind);
            } catch (RemoteException | RuntimeException unavailable) {
            } finally {
                if (capture == null) BorrowedCameraCapture.closeFile(file);
            }
            BorrowedCameraCapture received = capture;
            main.post(() -> {
                if (cancelCapture != timeout || isFinishing() || isDestroyed()) {
                    if (received != null) received.close();
                    return;
                }
                main.removeCallbacks(timeout);
                cancelCapture = null;
                if (received == null) {
                    notifyCallback(callback, claim, AlphaIpcContract.FAIL_NOT_READY);
                } else {
                    launchCameraCapture(new VerifiedOpen(AlphaCameraCaptureHandoff.URI, claim, ticket, nonce, null, callback, received), main);
                }
                finish();
            });
        }, "AlphaCameraCaptureAcquire");
        worker.start();
        return true;
    }

    private void launchCameraCapture(VerifiedOpen open, Handler main) {
        String token = storeHandoffAt(open, SystemClock.elapsedRealtime());
        Intent launch = new Intent(AlphaIpcContract.ACTION_AGENT_OPEN, Uri.parse(AlphaCameraCaptureHandoff.URI))
            .setClassName(getPackageName(), "ai.alphacompute.suiteapp.SuiteCameraCaptureActivity")
            .putExtra(EXTRA_INTERNAL_HANDOFF, token)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        try {
            startActivity(launch);
            main.postDelayed(() -> {
                VerifiedOpen lost = removeHandoff(token);
                if (lost != null) reject(lost, AlphaIpcContract.FAIL_BROKEN);
            }, HANDOFF_TTL_MS);
        } catch (RuntimeException unavailable) {
            VerifiedOpen lost = removeHandoff(token);
            if (lost != null) reject(lost, AlphaIpcContract.FAIL_BROKEN);
        }
    }

    private void handleIncoming(Intent incoming) {
        if (incoming == null || !AlphaIpcContract.ACTION_AGENT_OPEN.equals(incoming.getAction())) return;
        String claimId = incoming.getStringExtra(AlphaIpcContract.EXTRA_CLAIM_ID);
        if (!isVerifiedCoreCaller()) {
            Log.w(TAG, "event=agent_open_rejected component=trampoline reason=unverified_caller");
            rejectCallback(incoming.getExtras(), claimId, AlphaIpcContract.FAIL_UNAUTHORIZED);
            return;
        }
        String payload = incoming.getStringExtra(AlphaIpcContract.EXTRA_PAYLOAD);
        if (payload != null && payload.getBytes(StandardCharsets.UTF_8).length > AlphaIpcContract.MAX_INTENT_PAYLOAD_BYTES) {
            Log.w(TAG, "event=agent_open_rejected component=trampoline reason=payload_too_large");
            rejectCallback(incoming.getExtras(), claimId, AlphaIpcContract.FAIL_TOO_LARGE);
            return;
        }
        IAlphaActionCallback callback = extractCallback(incoming.getExtras());
        Uri data = incoming.getData();
        String token = storeHandoffAt(
            new VerifiedOpen(
                data == null ? null : data.toString(),
                claimId,
                incoming.getIntExtra(AlphaIpcContract.EXTRA_TICKET, 0),
                incoming.getStringExtra(AlphaIpcContract.EXTRA_NONCE),
                payload,
                callback
            ),
            SystemClock.elapsedRealtime()
        );
        Intent launch = getPackageManager().getLaunchIntentForPackage(getPackageName());
        if (launch == null) {
            removeHandoff(token);
            rejectCallback(incoming.getExtras(), claimId, AlphaIpcContract.FAIL_NOT_READY);
            return;
        }
        launch.setAction(AlphaIpcContract.ACTION_AGENT_OPEN);
        launch.setData(data);
        launch.putExtra(EXTRA_INTERNAL_HANDOFF, token);
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        try {
            startActivity(launch);
        } catch (RuntimeException unavailable) {
            removeHandoff(token);
            rejectCallback(incoming.getExtras(), claimId, AlphaIpcContract.FAIL_BROKEN);
        }
    }

    private boolean isVerifiedCoreCaller() {
        if (!AlphaIpcContract.hasSameSignatureAsCore(this)) return false;
        if (Build.VERSION.SDK_INT >= 34) {
            String launchedFrom = getLaunchedFromPackage();
            return AlphaIpcContract.CORE_PACKAGE.equals(launchedFrom);
        }
        return true;
    }

    private static IAlphaActionCallback extractCallback(Bundle extras) {
        if (extras == null) return null;
        IBinder binder = extras.getBinder(AlphaIpcContract.EXTRA_CALLBACK);
        return binder == null ? null : IAlphaActionCallback.Stub.asInterface(binder);
    }

    private static void rejectCallback(Bundle extras, String claimId, String errorCode) {
        notifyCallback(extractCallback(extras), claimId, errorCode);
    }

    private static void notifyRejected(List<VerifiedOpen> entries, String errorCode) {
        for (VerifiedOpen entry : entries) {
            reject(entry, errorCode);
        }
    }

    static void reject(VerifiedOpen entry, String errorCode) {
        if (entry.cameraCapture() != null) entry.cameraCapture().close();
        notifyCallback(entry.callback(), entry.claimId(), errorCode);
    }

    private static void notifyCallback(IAlphaActionCallback callback, String claimId, String errorCode) {
        if (callback == null) return;
        try {
            callback.onResult(claimId == null ? "" : claimId, false, null, errorCode);
        } catch (RemoteException ignored) {
        }
    }
}
