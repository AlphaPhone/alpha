package ai.alphacompute.notifications;

import android.app.Service;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;
import java.util.Collections;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONException;

/**
 * Binder bridge hosted inside {@code ai.alphacompute.alphaphone} that receives sanitized
 * notification batches solely from the platform-signed {@code AlphaNotificationAssistant}
 * system package and forwards them to Alpha's local agent router via {@link NotificationSummaryClient}.
 */
public final class AlphaNotificationSummaryBridgeService extends Service {
    /** Sole authorized platform-signed NAS caller package. */
    public static final String NAS_PACKAGE = "ai.alphacompute.notificationassistant";

    /** Shared Binder descriptor matching {@code AlphaNotificationAssistantService}. */
    public static final String BRIDGE_DESCRIPTOR =
            "ai.alphacompute.notifications.IAlphaNotificationSummaryBridge";

    /** Binder transaction code for single-batch summary requests. */
    public static final int TRANSACTION_SUMMARIZE = IBinder.FIRST_CALL_TRANSACTION;

    private static final AtomicReference<NotificationSummaryClient> CLIENT_REF =
            new AtomicReference<>();
    private static final AtomicReference<Set<String>> OPTED_OUT_REF =
            new AtomicReference<>(Collections.emptySet());

    /** Configures the active {@link NotificationSummaryClient} bound to the resident agent. */
    public static void configureClient(NotificationSummaryClient client) {
        CLIENT_REF.set(client);
    }

    /** Updates the cached set of owner-excluded packages mirrored from agent policy. */
    public static void setOptedOutPackages(Set<String> packages) {
        OPTED_OUT_REF.set(packages == null ? Collections.emptySet() : Set.copyOf(packages));
    }

    private final Binder binder = new Binder() {
        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
                throws RemoteException {
            if (code != TRANSACTION_SUMMARIZE) {
                return super.onTransact(code, data, reply, flags);
            }
            data.enforceInterface(BRIDGE_DESCRIPTOR);
            enforceVerifiedNasCaller();
            final String requestJson = data.readString();
            final NotificationSummaryClient client = CLIENT_REF.get();
            final NotificationSummaryClient effective = client != null
                    ? client
                    : new NotificationSummaryClient(null);
            try {
                final String response = effective
                        .handleBridgeRequestJson(requestJson, OPTED_OUT_REF.get())
                        .toString();
                reply.writeNoException();
                reply.writeString(response);
                return true;
            } catch (JSONException failed) {
                reply.writeNoException();
                reply.writeString("{\"redacted\":true}");
                return true;
            }
        }
    };

    @Override
    public IBinder onBind(Intent intent) {
        return binder;
    }

    private void enforceVerifiedNasCaller() {
        final int callingUid = Binder.getCallingUid();
        if (callingUid <= 0) {
            throw new SecurityException("Invalid calling UID");
        }
        final PackageManager pm = getPackageManager();
        if (pm == null) {
            throw new SecurityException("PackageManager unavailable");
        }
        final String[] packages = pm.getPackagesForUid(callingUid);
        if (packages == null || packages.length != 1 || !NAS_PACKAGE.equals(packages[0])) {
            throw new SecurityException("Caller is not AlphaNotificationAssistant");
        }
        try {
            final PackageInfo info = pm.getPackageInfo(NAS_PACKAGE, PackageManager.MATCH_SYSTEM_ONLY);
            if (info == null || info.applicationInfo == null) {
                throw new SecurityException("AlphaNotificationAssistant is not a system package");
            }
            final int flags = info.applicationInfo.flags;
            final boolean isSystem = (flags
                    & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0;
            if (!isSystem || !info.applicationInfo.enabled) {
                throw new SecurityException("AlphaNotificationAssistant is inactive");
            }
            if (pm.checkSignatures("android", NAS_PACKAGE) != PackageManager.SIGNATURE_MATCH) {
                throw new SecurityException("AlphaNotificationAssistant is not platform-signed");
            }
        } catch (PackageManager.NameNotFoundException missing) {
            throw new SecurityException("AlphaNotificationAssistant not installed", missing);
        }
    }
}
