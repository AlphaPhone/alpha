package ai.alphacompute.alphaphone.signal;

import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.json.JSONException;
import org.json.JSONObject;

public final class SignalDeviceSync {
    public enum Result {
        REQUESTED(200, "OK", ""),
        NOT_LINKED(409, "NOT_LINKED", "Link this device to Signal before syncing."),
        PRIMARY(200, "OK", ""),
        OFFLINE(503, "OFFLINE", "Signal is reconnecting. Try again when connected."),
        UNCONFIRMED(502, "UNCONFIRMED", "Signal did not confirm the sync request."),
        BUSY(429, "RATE_LIMITED", "Wait 15 seconds before requesting another sync."),
        STALE(409, "STALE", "Signal account changed."),
        UNSUPPORTED(501, "NOT_IMPLEMENTED", "Phone sync is unavailable.");

        public final int status;
        private final String code;
        private final String message;

        Result(int status, String code, String message) {
            this.status = status;
            this.code = code;
            this.message = message;
        }

        public JSONObject body() {
            try {
                JSONObject body = new JSONObject().put("ok", status == 200).put("requested", this == REQUESTED);
                if (this == PRIMARY) return body.put("reason", "primary_device");
                return status == 200 ? body : body.put("code", code).put("error", message);
            } catch (JSONException impossible) {
                throw new IllegalStateException(impossible);
            }
        }
    }

    @FunctionalInterface
    public interface Request {
        Result dispatch(BooleanSupplier active);
    }

    @FunctionalInterface
    interface Sender {
        boolean send(int type, long timestamp) throws Exception;
    }

    static final long COOLDOWN_NS = TimeUnit.SECONDS.toNanos(15);
    public static final long TIMEOUT_NS = TimeUnit.SECONDS.toNanos(25);
    private boolean sending;
    private boolean requested;
    private Long lastAttempt;

    synchronized boolean requested() {
        return requested;
    }

    synchronized long remainingCooldown(long now) {
        return lastAttempt == null ? 0L : Math.max(0L, COOLDOWN_NS - (now - lastAttempt));
    }

    Result request(
        SignalEncryptedStore.AccountState account,
        boolean connected,
        long now,
        BooleanSupplier current,
        Sender sender
    ) {
        if (account == null || !account.isLinked()) return Result.NOT_LINKED;
        if (account.deviceId() == 1) return Result.PRIMARY;
        if (!connected) return Result.OFFLINE;
        if (!current.getAsBoolean()) return Result.STALE;
        synchronized (this) {
            if (sending || remainingCooldown(now) > 0L) return Result.BUSY;
            lastAttempt = now;
            sending = true;
        }
        try {
            long timestamp = System.currentTimeMillis();
            boolean confirmed = true;
            for (int type : SignalClientEngine.LibSignalClientEngine.INITIAL_SYNC_REQUEST_TYPES) {
                if (!current.getAsBoolean()) return Result.STALE;
                if (!sender.send(type, timestamp++)) confirmed = false;
            }
            if (!current.getAsBoolean()) return Result.STALE;
            if (!confirmed) return Result.UNCONFIRMED;
            synchronized (this) {
                requested = true;
            }
            return Result.REQUESTED;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return Result.STALE;
        } catch (Exception failed) {
            return Result.UNCONFIRMED;
        } finally {
            synchronized (this) {
                sending = false;
            }
        }
    }
}
