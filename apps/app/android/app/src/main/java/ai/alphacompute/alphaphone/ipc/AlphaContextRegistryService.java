package ai.alphacompute.alphaphone.ipc;

import ai.alphacompute.alphaphone.BuildConfig;
import ai.alphacompute.alphaphone.overlay.AlphaFloatingOverlayController;
import ai.alphacompute.ipc.AlphaCameraCaptureHandoff;
import ai.alphacompute.ipc.AlphaIpcContract;
import ai.alphacompute.ipc.AlphaSuitePolicy;
import ai.alphacompute.ipc.IAlphaBrowserPageSource;
import ai.alphacompute.ipc.IAlphaContextObserver;
import ai.alphacompute.ipc.IAlphaContextRegistry;
import ai.alphacompute.ipc.IAlphaFilesActionSource;
import android.app.Service;
import android.content.Intent;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.RemoteCallbackList;
import android.os.RemoteException;
import android.os.SystemClock;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

/** Signature-protected Binder registry holding the active foreground Alpha app's bounded context snapshot. */
public final class AlphaContextRegistryService extends Service {
    private record ActiveContext(
        String packageName,
        String view,
        String route,
        String snapshotJson,
        boolean sensitive,
        long updatedAt,
        long expiresAt
    ) {
        boolean expired(long now) {
            return now < updatedAt || now >= expiresAt;
        }

        String toWireJson(long publication) {
            JSONObject out = new JSONObject();
            try {
                out.put("packageName", packageName)
                    .put("view", view)
                    .put("route", route == null ? "" : route)
                    .put("sensitive", sensitive)
                    .put("updatedAt", updatedAt)
                    .put("expiresAt", expiresAt);
                if (AlphaIpcContract.NATIVE_BROWSER_PACKAGE.equals(packageName)) {
                    out.put("browserPublication", publication);
                }
                Object parsed = snapshotJson == null || snapshotJson.isBlank()
                    ? new JSONObject()
                    : new JSONTokener(snapshotJson).nextValue();
                out.put("snapshot", parsed);
            } catch (JSONException fallback) {
                try {
                    out.put("snapshot", new JSONObject());
                } catch (JSONException impossible) {
                    throw new IllegalStateException(impossible);
                }
            }
            return out.toString();
        }
    }

    private record BrowserPageVisit(String route, long firstPublication) {}

    private record ClientRegistration(
        String packageName,
        IBinder token,
        IBinder.DeathRecipient deathRecipient
    ) {
        void unlink() {
            if (token == null || deathRecipient == null) return;
            try {
                token.unlinkToDeath(deathRecipient, 0);
            } catch (RuntimeException ignored) {
            }
        }
    }

    private record ForegroundAppBarOwner(
        String packageName,
        IBinder token,
        long topSinceNanos,
        IBinder.DeathRecipient deathRecipient
    ) {
        boolean matches(String ownerPackage, IBinder ownerToken, long mark) {
            return packageName.equals(ownerPackage) && token.equals(ownerToken) && topSinceNanos == mark;
        }

        void unlink() {
            try {
                token.unlinkToDeath(deathRecipient, 0);
            } catch (RuntimeException ignored) {
            }
        }
    }

    private static final String NATIVE_CALENDAR_PACKAGE = "ai.alphacompute.native.calendar";
    private static final Object STATE_LOCK = new Object();
    private static final CopyOnWriteArrayList<CountDownLatch> CONTEXT_CHANGE_WAITERS = new CopyOnWriteArrayList<>();
    private static volatile ActiveContext currentContext;
    private static long browserPublication;
    private static long signedCalendarVisitSerial;
    private static volatile String foregroundRegisteredPackage = "";
    private static volatile String foregroundRegisteredView = "";
    private static volatile long foregroundRegisteredUpdatedAt;
    private static volatile AlphaContextRegistryService liveInstance;

    private volatile AlphaSuitePolicy policy = AlphaSuitePolicy.defaults();
    private final RemoteCallbackList<IAlphaContextObserver> observers = new RemoteCallbackList<>();
    private final Map<IBinder, ClientRegistration> clientRegistrations = new ConcurrentHashMap<>();
    private volatile ClientRegistration unscopedBrowserSource;
    private volatile ClientRegistration unscopedFilesSource;
    private ClientRegistration contextVisit;
    private BrowserPageVisit browserPageVisit;
    private long newestVisitNanos;
    private long activeCalendarVisitSerial;
    private final Object appBarLock = new Object();
    private final Object systemSheetLock = new Object();
    private final Handler appBarEvents = new Handler(Looper.getMainLooper());
    private ForegroundAppBarOwner foregroundAppBarOwner;
    private long newestAppBarTopSinceNanos;
    private ForegroundAppBarOwner foregroundSystemSheetOwner;
    private long newestSystemSheetId;

    private final IAlphaContextRegistry.Stub binder = new IAlphaContextRegistry.Stub() {
        @Override public void publishContext(String view, String route, String snapshotJson, boolean sensitive, long leaseMs) {
            publish(requireAuthorizedPackage(), null, 0L, view, route, snapshotJson, sensitive, leaseMs);
        }

        @Override public boolean registerBrowserVisit(IAlphaBrowserPageSource source, long resumedAtNanos) {
            return source != null && signedBrowserCaller(requireAuthorizedPackage())
                && claimBrowserVisit(source.asBinder(), resumedAtNanos);
        }

        @Override public boolean publishBrowserContext(
            IAlphaBrowserPageSource source, String route, String snapshotJson, boolean sensitive, long leaseMs
        ) {
            String callingPkg = requireAuthorizedPackage();
            return source != null && source.asBinder() != null && signedBrowserCaller(callingPkg)
                && publish(callingPkg, source.asBinder(), 0L, "browser", route, snapshotJson, sensitive, leaseMs);
        }

        @Override public boolean clearBrowserContext(IAlphaBrowserPageSource source, boolean release) {
            String callingPkg = requireAuthorizedPackage();
            return source != null && source.asBinder() != null && signedBrowserCaller(callingPkg)
                && clearOwnedContext(callingPkg, "browser", source.asBinder(), 0L, release ? Release.VISIT : Release.NONE);
        }

        @Override public boolean publishForegroundContext(IBinder token, long topSinceNanos, String view,
            String route, String snapshotJson, boolean sensitive, long leaseMs) {
            String pkg = requireAuthorizedPackage();
            if (token == null || topSinceNanos <= 0 || AlphaIpcContract.NATIVE_BROWSER_PACKAGE.equals(pkg)
                || !AlphaCameraCaptureHandoff.signedOnlyPackage(AlphaContextRegistryService.this, Binder.getCallingUid(), pkg)
                || ("files".equals(view) && DriveCloudRequest.CALLER.equals(pkg) && !isFilesActionSource(token))) return false;
            return publish(pkg, token, topSinceNanos, view, route, snapshotJson, sensitive, leaseMs);
        }

        @Override public boolean clearForegroundContext(IBinder token, long topSinceNanos, boolean release) {
            String pkg = requireAuthorizedPackage();
            return token != null && topSinceNanos > 0 && !AlphaIpcContract.NATIVE_BROWSER_PACKAGE.equals(pkg)
                && AlphaCameraCaptureHandoff.signedOnlyPackage(AlphaContextRegistryService.this, Binder.getCallingUid(), pkg)
                && clearOwnedContext(pkg, null, token, topSinceNanos, release ? Release.VISIT : Release.NONE);
        }

        private boolean publish(String callingPkg, IBinder token, long topSinceNanos, String view, String route,
            String snapshotJson, boolean sensitive, long leaseMs) {
            if (view == null || view.isBlank()) {
                throw new IllegalArgumentException("Context view is required");
            }
            AlphaSuitePolicy.AppRule rule = policy.ruleForPackage(callingPkg);
            if (rule != null && !isViewAuthorizedForRule(rule, view)) {
                throw new SecurityException("Package " + callingPkg + " cannot publish context for view " + view);
            }
            if ("drive".equalsIgnoreCase(view)) {
                if (!DriveCloudRequest.CALLER.equals(callingPkg)) return false;
                route = "/";
                snapshotJson = "{}";
                sensitive = true;
            }
            String bounded = snapshotJson == null ? "{}" : snapshotJson;
            if (bounded.getBytes(StandardCharsets.UTF_8).length > AlphaIpcContract.MAX_CONTEXT_SNAPSHOT_BYTES) {
                throw new IllegalArgumentException("Context snapshot exceeds 32 KiB limit");
            }
            long now = System.currentTimeMillis();
            long clampedLease = Math.max(1_000L, Math.min(AlphaIpcContract.MAX_CONTEXT_LEASE_MS, leaseMs));
            ActiveContext next = new ActiveContext(
                callingPkg,
                view,
                route == null ? "" : route,
                bounded,
                sensitive,
                now,
                now + clampedLease
            );
            boolean notifyOverlay;
            boolean stateChanged;
            ClientRegistration retired = null;
            synchronized (STATE_LOCK) {
                boolean wasAssistant = assistantInFront();
                boolean hadSignedForeground = hasSignedForegroundVisitLocked();
                if (topSinceNanos > 0) {
                    ClientRegistration prior = contextVisit;
                    if (!claimVisitLocked(callingPkg, token, topSinceNanos)) return false;
                    if (contextVisit != prior) retired = prior;
                } else if (!ownsRegistrationLocked(callingPkg, token)) return false;
                ActiveContext previous = currentContext;
                stateChanged = retired != null || previous == null || previous.expired(now)
                    || !previous.packageName().equals(next.packageName())
                    || !previous.view().equals(next.view())
                    || previous.sensitive() != next.sensitive()
                    || !previous.route().equals(next.route())
                    || !previous.snapshotJson().equals(next.snapshotJson());
                if (stateChanged && AlphaIpcContract.NATIVE_BROWSER_PACKAGE.equals(callingPkg)) {
                    browserPublication++;
                    boolean covered = sensitive && "/browser/sensitive".equals(next.route());
                    boolean visible = !sensitive && next.route().startsWith("/browser/tab/");
                    boolean continuous = contextVisit != null && retired == null && browserPageVisit != null
                        && previous != null && !previous.expired(now) && callingPkg.equals(previous.packageName());
                    if (!continuous || !(covered || visible && previous.sensitive() && browserPageVisit.route().equals(next.route()))) {
                        browserPageVisit = visible && contextVisit != null ? new BrowserPageVisit(next.route(), browserPublication) : null;
                    }
                }
                currentContext = next;
                foregroundRegisteredPackage = callingPkg;
                foregroundRegisteredView = view;
                foregroundRegisteredUpdatedAt = now;
                if (topSinceNanos > 0 && contextVisit != null && contextVisit.token().isBinderAlive()
                    && NATIVE_CALENDAR_PACKAGE.equals(callingPkg) && "calendar".equals(view) && !sensitive) {
                    boolean sameActiveCalendarVisit = activeCalendarVisitSerial > 0L && retired == null
                        && previous != null && !previous.expired(now) && !previous.sensitive()
                        && NATIVE_CALENDAR_PACKAGE.equals(previous.packageName())
                        && "calendar".equals(previous.view());
                    if (!sameActiveCalendarVisit) {
                        activeCalendarVisitSerial = ++signedCalendarVisitSerial;
                    }
                } else {
                    activeCalendarVisitSerial = 0L;
                }
                boolean isAssistant = AlphaFloatingOverlayController.NATIVE_ASSISTANT_PACKAGE.equals(callingPkg);
                notifyOverlay = wasAssistant != isAssistant
                    || hadSignedForeground != hasSignedForegroundVisitLocked();
            }
            if (retired != null) retired.unlink();
            boolean clearedSystemSheet = topSinceNanos > 0 && clearSystemSheetSupersededBy(topSinceNanos);
            if (stateChanged) {
                notifyContextChangeWaiters();
                if (BuildConfig.ALPHA_CORE_HEADLESS && isFilesListing(callingPkg, view, bounded, sensitive)) {
                    var context = AlphaContextRegistryService.this;
                    getMainExecutor().execute(() -> AlphaFloatingOverlayController.shared(context).onFilesListing());
                }
            }
            broadcastContext();
            if (notifyOverlay || clearedSystemSheet) {
                notifyForegroundAppBarChanged();
            }
            return true;
        }

        @Override public void clearContext(String view) {
            clearOwnedContext(requireAuthorizedPackage(), view, null, 0L, Release.NONE);
        }

        @Override public String getActiveContextJson() {
            String callingPkg = requireAuthorizedPackage();
            if (!policy.isActiveContextReadAllowed(callingPkg)) {
                throw new SecurityException("Active context read not permitted for " + callingPkg);
            }
            return currentActiveContextJson();
        }

        @Override public void registerContextObserver(IAlphaContextObserver observer) {
            String callingPkg = requireAuthorizedPackage();
            if (!policy.isActiveContextReadAllowed(callingPkg)) {
                throw new SecurityException("Context observer not permitted for " + callingPkg);
            }
            if (observer != null) {
                observers.register(observer);
            }
        }

        @Override public void unregisterContextObserver(IAlphaContextObserver observer) {
            requireAuthorizedPackage();
            if (observer != null) {
                observers.unregister(observer);
            }
        }

        @Override public void registerClient(IBinder clientToken) {
            String callingPkg = requireAuthorizedPackage();
            if (clientToken == null) return;
            IBinder.DeathRecipient recipient = () -> handleClientDied(callingPkg, clientToken);
            ClientRegistration registration = new ClientRegistration(callingPkg, clientToken, recipient);
            ClientRegistration previous = clientRegistrations.put(clientToken, registration);
            if (previous != null) {
                previous.unlink();
            }
            try {
                clientToken.linkToDeath(recipient, 0);
                if (DriveCloudRequest.CALLER.equals(callingPkg)
                    && AlphaCameraCaptureHandoff.signedOnlyPackage(AlphaContextRegistryService.this, Binder.getCallingUid(), callingPkg)
                    && isFilesActionSource(clientToken)) {
                    unscopedFilesSource = registration;
                }
                if (signedBrowserCaller(callingPkg) && isBrowserPageSource(clientToken)) {
                    synchronized (STATE_LOCK) {
                        if (contextVisit == null) unscopedBrowserSource = registration;
                    }
                }
            } catch (RemoteException alreadyDead) {
                clientRegistrations.remove(clientToken, registration);
                handleClientDied(callingPkg, clientToken);
            }
        }

        @Override public void setForegroundAppBar(IBinder clientToken, long topSinceNanos, boolean visible) {
            String callingPkg = requireAuthorizedPackage();
            boolean dockOnly = dockOnlyPackage(callingPkg)
                && AlphaCameraCaptureHandoff.signedOnlyPackage(AlphaContextRegistryService.this, Binder.getCallingUid(), callingPkg);
            if ((!dockOnly && !policy.ownsCommunicationsBar(callingPkg)) || clientToken == null
                || topSinceNanos <= 0 || topSinceNanos > SystemClock.elapsedRealtimeNanos()) return;
            if (visible) {
                claimForegroundAppBar(callingPkg, clientToken, topSinceNanos);
            } else {
                releaseForegroundAppBar(callingPkg, clientToken, topSinceNanos);
            }
        }

        @Override public void setForegroundSystemSheet(IBinder clientToken, long sheetId, boolean visible) {
            String callingPkg = requireAuthorizedPackage();
            if (!AlphaCameraCaptureHandoff.signedOnlyPackage(AlphaContextRegistryService.this, Binder.getCallingUid(), callingPkg)
                || clientToken == null || sheetId <= 0 || sheetId > SystemClock.elapsedRealtimeNanos()) return;
            if (visible) {
                claimForegroundSystemSheet(callingPkg, clientToken, sheetId);
            } else {
                releaseForegroundSystemSheet(callingPkg, clientToken, sheetId);
            }
        }
    };

    /** Validates that a suite package may only publish foreground context for its own authorized view. */
    public static boolean isViewAuthorizedForRule(AlphaSuitePolicy.AppRule rule, String view) {
        if (rule == null || view == null || view.isBlank()) return false;
        if ("drive".equalsIgnoreCase(view)) {
            return "native_files".equals(rule.id()) && DriveCloudRequest.CALLER.equals(rule.applicationId());
        }
        if (rule.view() != null) {
            return rule.view().equals(view);
        }
        String id = rule.id();
        if (id != null && id.startsWith("native_")) {
            String nativeView = id.substring("native_".length());
            return nativeView.equalsIgnoreCase(view) || id.equalsIgnoreCase(view);
        }
        return true;
    }

    private boolean signedBrowserCaller(String callingPkg) {
        return AlphaIpcContract.NATIVE_BROWSER_PACKAGE.equals(callingPkg)
            && AlphaCameraCaptureHandoff.signedOnlyPackage(this, Binder.getCallingUid(), callingPkg);
    }

    static boolean isFilesListing(String pkg, String view, String snapshot, boolean sensitive) {
        if (sensitive || !DriveCloudRequest.CALLER.equals(pkg) || !"files".equals(view)) return false;
        try {
            var frame = new JSONObject(snapshot);
            return "browse".equals(frame.opt("screen")) && "browse".equals(frame.getJSONObject("meta").opt("section"));
        } catch (JSONException | RuntimeException invalid) {
            return false;
        }
    }

    static boolean isFilesActionSource(IBinder token) {
        if (token == null || !token.isBinderAlive()) return false;
        if (token instanceof IAlphaFilesActionSource) return true;
        if (Looper.myLooper() == Looper.getMainLooper()) return false;
        try {
            return IAlphaFilesActionSource.DESCRIPTOR.equals(token.getInterfaceDescriptor());
        } catch (RemoteException | RuntimeException unavailable) {
            return false;
        }
    }

    /** Drive has the Files UID but never owns a local listing. The app verifies the exact visit again. */
    public static IAlphaFilesActionSource currentFilesSource() {
        synchronized (STATE_LOCK) {
            var service = liveInstance;
            var current = currentContext;
            if (service == null || current == null || current.expired(System.currentTimeMillis())
                || current.sensitive() || !"files".equals(current.view())
                || !DriveCloudRequest.CALLER.equals(current.packageName())) return null;
            var source = service.contextVisit;
            if (source == null) {
                source = service.unscopedFilesSource;
                if (source == null || service.clientRegistrations.get(source.token()) != source) return null;
            }
            return source.token().isBinderAlive() ? IAlphaFilesActionSource.Stub.asInterface(source.token()) : null;
        }
    }

    static boolean isBrowserPageSource(IBinder token) {
        if (token == null || !token.isBinderAlive()) return false;
        if (token instanceof IAlphaBrowserPageSource) return true;
        if (Looper.myLooper() == Looper.getMainLooper()) return false;
        try {
            return IAlphaBrowserPageSource.DESCRIPTOR.equals(token.getInterfaceDescriptor());
        } catch (RemoteException | RuntimeException unavailable) {
            return false;
        }
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    private boolean claimVisitLocked(String pkg, IBinder token, long topSinceNanos) {
        if (liveInstance != this || topSinceNanos <= 0 || topSinceNanos > SystemClock.elapsedRealtimeNanos()
            || topSinceNanos < newestVisitNanos || !token.isBinderAlive()) return false;
        if (topSinceNanos == newestVisitNanos) return ownsRegistrationLocked(pkg, token);
        if (AlphaIpcContract.NATIVE_BROWSER_PACKAGE.equals(pkg) && contextVisit != null
            && contextVisit.token().equals(token)) return false;
        IBinder.DeathRecipient death = () -> clearOwnedContext(pkg, null, token, topSinceNanos, Release.VISIT);
        try {
            token.linkToDeath(death, 0);
        } catch (RemoteException alreadyDead) {
            return false;
        }
        contextVisit = new ClientRegistration(pkg, token, death);
        browserPageVisit = null;
        newestVisitNanos = topSinceNanos;
        return true;
    }

    private boolean claimBrowserVisit(IBinder token, long resumedAtNanos) {
        if (!isBrowserPageSource(token)) return false;
        ClientRegistration retired;
        boolean changed;
        boolean notifyOverlay;
        synchronized (STATE_LOCK) {
            boolean wasAssistant = assistantInFront();
            boolean hadSignedForeground = hasSignedForegroundVisitLocked();
            retired = contextVisit;
            if (!claimVisitLocked(AlphaIpcContract.NATIVE_BROWSER_PACKAGE, token, resumedAtNanos)) return false;
            if (retired == contextVisit) return true;
            unscopedBrowserSource = null;
            changed = currentContext != null;
            currentContext = null;
            clearForegroundRegisteredLocked();
            notifyOverlay = wasAssistant != assistantInFront()
                || hadSignedForeground != hasSignedForegroundVisitLocked();
        }
        if (retired != null) retired.unlink();
        boolean clearedSystemSheet = clearSystemSheetSupersededBy(resumedAtNanos);
        if (changed) {
            notifyContextChangeWaiters();
            broadcastContext();
        }
        if (notifyOverlay || clearedSystemSheet) {
            notifyForegroundAppBarChanged();
        }
        return true;
    }

    private boolean ownsRegistrationLocked(String packageName, IBinder token) {
        if (liveInstance != this) return false;
        return contextVisit == null ? token == null
            : contextVisit.packageName().equals(packageName) && contextVisit.token().equals(token);
    }

    private enum Release { NONE, VISIT, LAST_CLIENT }

    private boolean clearOwnedContext(String callingPkg, String view, IBinder token, long topSinceNanos, Release release) {
        boolean changed = false;
        boolean notifyOverlay = false;
        ClientRegistration retired = null;
        synchronized (STATE_LOCK) {
            if (!ownsRegistrationLocked(callingPkg, token) || (topSinceNanos > 0 && topSinceNanos != newestVisitNanos)) return false;
            if (release == Release.LAST_CLIENT) {
                for (ClientRegistration remaining : clientRegistrations.values()) {
                    if (callingPkg.equals(remaining.packageName())) return false;
                }
            }
            boolean wasAssistant = assistantInFront();
            boolean hadSignedForeground = hasSignedForegroundVisitLocked();
            if (release == Release.VISIT && token != null) {
                retired = contextVisit;
                contextVisit = null;
            }
            if (AlphaIpcContract.NATIVE_BROWSER_PACKAGE.equals(callingPkg)) browserPageVisit = null;
            ActiveContext existing = currentContext;
            if (existing != null
                && existing.packageName().equals(callingPkg)
                && (view == null || view.isEmpty() || existing.view().equals(view))) {
                currentContext = null;
                changed = true;
            }
            if (callingPkg.equals(foregroundRegisteredPackage)
                && (view == null || view.isEmpty() || view.equals(foregroundRegisteredView))) {
                clearForegroundRegisteredLocked();
            }
            if (NATIVE_CALENDAR_PACKAGE.equals(callingPkg)
                && (release == Release.VISIT || view == null || view.isEmpty() || "calendar".equals(view))) {
                activeCalendarVisitSerial = 0L;
            }
            notifyOverlay = retired != null || wasAssistant != assistantInFront()
                || hadSignedForeground != hasSignedForegroundVisitLocked();
        }
        if (retired != null) retired.unlink();
        if (changed) {
            notifyContextChangeWaiters();
            broadcastContext();
        }
        if (notifyOverlay) {
            notifyForegroundAppBarChanged();
        }
        return true;
    }

    /** A new submission may resume the same signed tab across a temporary cover, never across a lease gap. */
    public static String resumedBrowserContext(long publication) {
        synchronized (STATE_LOCK) {
            var service = liveInstance;
            if (service == null || service.contextVisit == null || service.browserPageVisit == null
                || publication < service.browserPageVisit.firstPublication() || publication >= browserPublication
                || currentContext == null || !service.browserPageVisit.route().equals(currentContext.route())
                || currentBrowserSource() == null) return null;
            return currentContext.toWireJson(browserPublication);
        }
    }

    /** Returns only the signed Browser's live client while it owns a nonsensitive foreground publication. */
    public static IAlphaBrowserPageSource currentBrowserSource() {
        synchronized (STATE_LOCK) {
            var service = liveInstance;
            if (service == null || currentContext == null || currentContext.expired(System.currentTimeMillis())
                || currentContext.sensitive() || !AlphaIpcContract.NATIVE_BROWSER_PACKAGE.equals(currentContext.packageName())) {
                return null;
            }
            var registration = service.contextVisit;
            if (registration == null) {
                registration = service.unscopedBrowserSource;
                if (registration == null || service.clientRegistrations.get(registration.token()) != registration) return null;
            }
            return registration.token().isBinderAlive()
                ? IAlphaBrowserPageSource.Stub.asInterface(registration.token()) : null;
        }
    }

    /** In-process accessor for AlphaCore's {@code AlphaVoiceInteractionSession} to read unexpired active app context. */
    public static String currentActiveContextJson() {
        long now = System.currentTimeMillis();
        synchronized (STATE_LOCK) {
            ActiveContext existing = currentContext;
            if (existing == null) return null;
            if (existing.expired(now)) {
                currentContext = null;
                return null;
            }
            return existing.toWireJson(browserPublication);
        }
    }

    /** In-process accessor returning the unexpired foreground Alpha app package name, or empty string if none. */
    public static String currentActiveContextPackage() {
        long now = System.currentTimeMillis();
        synchronized (STATE_LOCK) {
            ActiveContext existing = currentContext;
            if (existing == null) return "";
            if (existing.expired(now)) {
                currentContext = null;
                return "";
            }
            return existing.packageName() == null ? "" : existing.packageName();
        }
    }

    /** Returns the foreground native app view that last published context and has not cleared or exited. */
    public static String currentForegroundRegisteredView() {
        AlphaContextRegistryService notifyService = null;
        String result = "";
        synchronized (STATE_LOCK) {
            if (foregroundRegisteredView != null && !foregroundRegisteredView.isEmpty()) {
                if (!isPackageRegisteredOrUnbound(foregroundRegisteredPackage)) {
                    AlphaContextRegistryService current = liveInstance;
                    boolean wasAssistant = assistantInFront();
                    boolean hadSignedForeground = current != null && current.hasSignedForegroundVisitLocked();
                    clearForegroundRegisteredLocked();
                    if (current != null && (wasAssistant != assistantInFront()
                        || hadSignedForeground != current.hasSignedForegroundVisitLocked())) {
                        notifyService = current;
                    }
                } else {
                    result = foregroundRegisteredView;
                }
            }
        }
        if (notifyService != null) notifyService.notifyForegroundAppBarChanged();
        return result;
    }

    /** Returns the foreground native app package that last published context and has not cleared or exited. */
    public static String currentForegroundRegisteredPackage() {
        AlphaContextRegistryService notifyService = null;
        String result = "";
        synchronized (STATE_LOCK) {
            if (foregroundRegisteredPackage != null && !foregroundRegisteredPackage.isEmpty()) {
                if (!isPackageRegisteredOrUnbound(foregroundRegisteredPackage)) {
                    AlphaContextRegistryService current = liveInstance;
                    boolean wasAssistant = assistantInFront();
                    boolean hadSignedForeground = current != null && current.hasSignedForegroundVisitLocked();
                    clearForegroundRegisteredLocked();
                    if (current != null && (wasAssistant != assistantInFront()
                        || hadSignedForeground != current.hasSignedForegroundVisitLocked())) {
                        notifyService = current;
                    }
                } else {
                    result = foregroundRegisteredPackage;
                }
            }
        }
        if (notifyService != null) notifyService.notifyForegroundAppBarChanged();
        return result;
    }

    /**
     * Returns the monotonic visit serial when signed Calendar owns an active, unexpired,
     * non-sensitive top-resumed foreground publication, or {@code 0} otherwise.
     * Leaving Calendar, becoming sensitive, expiring, Binder death, or another app taking
     * foreground immediately retires the serial so a later visit receives a new value.
     */
    public static long currentSignedCalendarVisit() {
        long now = System.currentTimeMillis();
        synchronized (STATE_LOCK) {
            AlphaContextRegistryService instance = liveInstance;
            ActiveContext current = currentContext;
            if (instance == null || instance.activeCalendarVisitSerial <= 0L || instance.contextVisit == null
                || current == null || current.expired(now) || current.sensitive()
                || !"calendar".equals(current.view())
                || !NATIVE_CALENDAR_PACKAGE.equals(current.packageName())
                || !NATIVE_CALENDAR_PACKAGE.equals(instance.contextVisit.packageName())
                || !NATIVE_CALENDAR_PACKAGE.equals(foregroundRegisteredPackage)
                || instance.contextVisit.token() == null || !instance.contextVisit.token().isBinderAlive()) {
                if (instance != null && (current == null || current.expired(now) || current.sensitive()
                    || instance.contextVisit == null || instance.contextVisit.token() == null
                    || !instance.contextVisit.token().isBinderAlive())) {
                    instance.activeCalendarVisitSerial = 0L;
                }
                return 0L;
            }
            return instance.activeCalendarVisitSerial;
        }
    }

    /** Whether a live, signed Alpha native foreground visit is currently confirmed on top. */
    public static boolean hasSignedForegroundVisit() {
        synchronized (STATE_LOCK) {
            AlphaContextRegistryService instance = liveInstance;
            return instance != null && instance.hasSignedForegroundVisitLocked();
        }
    }

    private boolean hasSignedForegroundVisitLocked() {
        if (liveInstance != this || contextVisit == null) return false;
        String pkg = contextVisit.packageName();
        IBinder token = contextVisit.token();
        if (pkg == null || pkg.isEmpty() || token == null || !token.isBinderAlive()) return false;
        return AlphaIpcContract.NATIVE_BROWSER_PACKAGE.equals(pkg)
            || pkg.equals(foregroundRegisteredPackage);
    }

    private static boolean assistantInFront() {
        return AlphaFloatingOverlayController.NATIVE_ASSISTANT_PACKAGE.equals(foregroundRegisteredPackage);
    }

    private static void clearForegroundRegisteredLocked() {
        foregroundRegisteredPackage = "";
        foregroundRegisteredView = "";
        foregroundRegisteredUpdatedAt = 0L;
        AlphaContextRegistryService instance = liveInstance;
        if (instance != null) instance.activeCalendarVisitSerial = 0L;
    }

    /** Clears the foreground visit even when its readable context has already expired. */
    public static void clearForegroundRegistered() {
        AlphaContextRegistryService service = null;
        synchronized (STATE_LOCK) {
            AlphaContextRegistryService current = liveInstance;
            boolean wasAssistant = assistantInFront();
            boolean hadSignedForeground = current != null && current.hasSignedForegroundVisitLocked();
            clearForegroundRegisteredLocked();
            if (current != null && (wasAssistant != assistantInFront()
                || hadSignedForeground != current.hasSignedForegroundVisitLocked())) {
                service = current;
            }
        }
        if (service != null) service.notifyForegroundAppBarChanged();
    }

    /** Registers a one-shot latch released when the active native context state changes or clears. */
    public static void registerContextChangeLatch(CountDownLatch latch) {
        if (latch != null) {
            CONTEXT_CHANGE_WAITERS.add(latch);
        }
    }

    /** Unregisters a previously registered context-change latch. */
    public static void unregisterContextChangeLatch(CountDownLatch latch) {
        if (latch != null) {
            CONTEXT_CHANGE_WAITERS.remove(latch);
        }
    }

    private static void notifyContextChangeWaiters() {
        if (CONTEXT_CHANGE_WAITERS.isEmpty()) return;
        for (CountDownLatch latch : CONTEXT_CHANGE_WAITERS) {
            CONTEXT_CHANGE_WAITERS.remove(latch);
            latch.countDown();
        }
    }

    private static boolean isPackageRegisteredOrUnbound(String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        AlphaContextRegistryService instance = liveInstance;
        if (instance == null) return true;
        if (instance.contextVisit != null && instance.contextVisit.packageName().equals(pkg)) {
            return instance.contextVisit.token().isBinderAlive();
        }
        if (instance.clientRegistrations.isEmpty()) return true;
        for (ClientRegistration registration : instance.clientRegistrations.values()) {
            if (pkg.equals(registration.packageName())
                && registration.token() != null
                && registration.token().isBinderAlive()) {
                return true;
            }
        }
        return false;
    }

    /** Whether the current Core registry has a live signed app that keeps its own bottom bar. */
    public static boolean hasForegroundAppBarOwner() {
        return !currentForegroundAppBarOwnerPackage().isEmpty();
    }

    /** Signed visits manage the resting dock and prevent a duplicate editor. They grant no foreground observation. */
    private static boolean dockOnlyPackage(String owner) {
        return AlphaIpcContract.NATIVE_CAMERA_PACKAGE.equals(owner)
            || AlphaIpcContract.OS_OVERLAY_PACKAGE.equals(owner)
            || AlphaFloatingOverlayController.NATIVE_ASSISTANT_PACKAGE.equals(owner);
    }

    public static boolean assistantOwnsRestingDock() {
        return AlphaFloatingOverlayController.NATIVE_ASSISTANT_PACKAGE.equals(currentDockOwnerPackage());
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    public static boolean splitSheetOwnsRestingDock() {
        return AlphaIpcContract.OS_OVERLAY_PACKAGE.equals(currentDockOwnerPackage());
    }

    public static boolean cameraOwnsRestingDock() {
        return AlphaIpcContract.NATIVE_CAMERA_PACKAGE.equals(currentDockOwnerPackage());
    }

    /** Only a communications app can report an app bar for foreground view resolution. */
    public static String currentForegroundAppBarOwnerPackage() {
        String owner = currentDockOwnerPackage();
        return dockOnlyPackage(owner) ? "" : owner;
    }

    /** Only a live, signed communications visit can hold an override to show the resting bar. */
    public static long currentForegroundAppBarVisit() {
        var owner = currentDockOwner();
        return owner == null || dockOnlyPackage(owner.packageName()) ? 0L : owner.topSinceNanos();
    }

    private static String currentDockOwnerPackage() {
        var owner = currentDockOwner();
        return owner == null ? "" : owner.packageName();
    }

    private static ForegroundAppBarOwner currentDockOwner() {
        AlphaContextRegistryService instance = liveInstance;
        if (instance == null) return null;
        synchronized (instance.appBarLock) {
            ForegroundAppBarOwner owner = instance.foregroundAppBarOwner;
            return liveInstance == instance && owner != null && owner.packageName() != null && owner.token().isBinderAlive()
                ? owner : null;
        }
    }

    /** Whether a signed Alpha activity currently reports an open system chooser/share sheet in front of it. */
    public static boolean hasForegroundSystemSheet() {
        AlphaContextRegistryService instance = liveInstance;
        if (instance == null) return false;
        ForegroundAppBarOwner dead = null;
        boolean active;
        synchronized (instance.systemSheetLock) {
            ForegroundAppBarOwner owner = instance.foregroundSystemSheetOwner;
            if (liveInstance != instance || owner == null) {
                active = false;
            } else if (!owner.token().isBinderAlive()) {
                dead = owner;
                instance.foregroundSystemSheetOwner = null;
                active = false;
            } else {
                active = true;
            }
        }
        if (dead != null) dead.unlink();
        return active;
    }

    private void claimForegroundSystemSheet(String packageName, IBinder token, long sheetId) {
        ForegroundAppBarOwner retired;
        synchronized (systemSheetLock) {
            if (liveInstance != this || sheetId <= newestSystemSheetId) return;
            if (!token.isBinderAlive()) return;
            IBinder.DeathRecipient death = () -> releaseForegroundSystemSheet(packageName, token, sheetId);
            try {
                token.linkToDeath(death, 0);
            } catch (RemoteException alreadyDead) {
                return;
            }
            retired = foregroundSystemSheetOwner;
            foregroundSystemSheetOwner = new ForegroundAppBarOwner(packageName, token, sheetId, death);
            newestSystemSheetId = sheetId;
        }
        if (retired != null) retired.unlink();
        notifyForegroundAppBarChanged();
    }

    private void releaseForegroundSystemSheet(String packageName, IBinder token, long sheetId) {
        ForegroundAppBarOwner retired;
        synchronized (systemSheetLock) {
            retired = foregroundSystemSheetOwner;
            if (retired == null || !retired.matches(packageName, token, sheetId)) return;
            foregroundSystemSheetOwner = null;
        }
        retired.unlink();
        notifyForegroundAppBarChanged();
    }

    private boolean clearSystemSheetSupersededBy(long newerNanos) {
        if (newerNanos <= 0L) return false;
        ForegroundAppBarOwner retired;
        synchronized (systemSheetLock) {
            retired = foregroundSystemSheetOwner;
            if (retired == null || newerNanos <= retired.topSinceNanos()) return false;
            foregroundSystemSheetOwner = null;
        }
        retired.unlink();
        return true;
    }

    private boolean clearSystemSheetMatching(String packageName) {
        ForegroundAppBarOwner retired;
        synchronized (systemSheetLock) {
            retired = foregroundSystemSheetOwner;
            if (retired == null || (packageName != null && !packageName.equals(retired.packageName()))) return false;
            foregroundSystemSheetOwner = null;
        }
        retired.unlink();
        return true;
    }

    private void claimForegroundAppBar(String packageName, IBinder token, long topSinceNanos) {
        ForegroundAppBarOwner retired;
        synchronized (appBarLock) {
            if (liveInstance != this || topSinceNanos <= newestAppBarTopSinceNanos) return;
            if (!token.isBinderAlive()) return;
            IBinder.DeathRecipient death = () -> releaseForegroundAppBar(packageName, token, topSinceNanos);
            try {
                token.linkToDeath(death, 0);
            } catch (RemoteException alreadyDead) {
                return;
            }
            retired = foregroundAppBarOwner;
            foregroundAppBarOwner = new ForegroundAppBarOwner(packageName, token, topSinceNanos, death);
            newestAppBarTopSinceNanos = topSinceNanos;
        }
        if (retired != null) retired.unlink();
        clearSystemSheetSupersededBy(topSinceNanos);
        notifyForegroundAppBarChanged();
    }

    private void releaseForegroundAppBar(String packageName, IBinder token, long topSinceNanos) {
        ForegroundAppBarOwner retired;
        synchronized (appBarLock) {
            retired = foregroundAppBarOwner;
            if (retired == null || !retired.matches(packageName, token, topSinceNanos)) return;
            foregroundAppBarOwner = null;
        }
        retired.unlink();
        notifyForegroundAppBarChanged();
    }

    private void notifyForegroundAppBarChanged() {
        if (BuildConfig.ALPHA_CORE_HEADLESS) {
            var app = getApplicationContext();
            appBarEvents.post(() -> AlphaFloatingOverlayController.shared(app).onForegroundAppBarChanged());
        }
    }

    /** Clears any context owned by {@code packageName} when that process exits or unbinds and notifies observers. */
    public static void clearForPackage(String packageName) {
        if (packageName != null && !packageName.isEmpty()) clearMatching(packageName);
    }

    /** A screen snapshot or remembered foreground package belongs only to its publishing resident. */
    public static void clearResident() {
        clearMatching(null);
    }

    private static void clearMatching(String packageName) {
        boolean changed = false;
        AlphaContextRegistryService notifyService = null;
        synchronized (STATE_LOCK) {
            AlphaContextRegistryService current = liveInstance;
            boolean wasAssistant = assistantInFront();
            boolean hadSignedForeground = current != null && current.hasSignedForegroundVisitLocked();
            ActiveContext existing = currentContext;
            if (existing != null && (packageName == null || packageName.equals(existing.packageName()))) {
                currentContext = null;
                changed = true;
            }
            if (packageName == null || packageName.equals(foregroundRegisteredPackage)) {
                clearForegroundRegisteredLocked();
            }
            if (current != null && (packageName == null || NATIVE_CALENDAR_PACKAGE.equals(packageName))) {
                current.activeCalendarVisitSerial = 0L;
            }
            if (current != null && (wasAssistant != assistantInFront()
                || hadSignedForeground != current.hasSignedForegroundVisitLocked())) {
                notifyService = current;
            }
        }
        AlphaContextRegistryService currentService = liveInstance;
        boolean clearedSystemSheet = currentService != null && currentService.clearSystemSheetMatching(packageName);
        if (changed) {
            notifyContextChangeWaiters();
            AlphaContextRegistryService instance = liveInstance;
            if (instance != null) instance.broadcastContext();
        }
        if (notifyService != null) notifyService.notifyForegroundAppBarChanged();
        else if (clearedSystemSheet) currentService.notifyForegroundAppBarChanged();
    }

    @Override public void onCreate() {
        super.onCreate();
        policy = AlphaSuitePolicyLoader.load(this);
        liveInstance = this;
    }

    @Override public IBinder onBind(Intent intent) {
        return binder;
    }

    @Override public void onDestroy() {
        ClientRegistration visit;
        boolean notifyVisitCleared;
        synchronized (STATE_LOCK) {
            boolean wasAssistant = assistantInFront();
            boolean hadSignedForeground = hasSignedForegroundVisitLocked();
            if (liveInstance == this) {
                if (wasAssistant) clearForegroundRegisteredLocked();
                liveInstance = null;
            }
            visit = contextVisit;
            contextVisit = null;
            activeCalendarVisitSerial = 0L;
            if (visit != null) {
                if (currentContext != null && visit.packageName().equals(currentContext.packageName())) currentContext = null;
                if (visit.packageName().equals(foregroundRegisteredPackage)) clearForegroundRegisteredLocked();
            }
            notifyVisitCleared = wasAssistant || hadSignedForeground;
        }
        if (visit != null) visit.unlink();
        ForegroundAppBarOwner retired;
        synchronized (appBarLock) {
            retired = foregroundAppBarOwner;
            foregroundAppBarOwner = null;
        }
        if (retired != null) {
            retired.unlink();
        }
        boolean clearedSystemSheet = clearSystemSheetMatching(null);
        if (retired != null || notifyVisitCleared || clearedSystemSheet) {
            notifyForegroundAppBarChanged();
        }
        for (ClientRegistration registration : clientRegistrations.values()) {
            registration.unlink();
        }
        clientRegistrations.clear();
        unscopedFilesSource = null;
        unscopedBrowserSource = null;
        observers.kill();
        super.onDestroy();
    }

    private void handleClientDied(String packageName, IBinder token) {
        ClientRegistration removed = clientRegistrations.remove(token);
        if (removed != null) {
            removed.unlink();
        }
        clearOwnedContext(packageName, null, null, 0L, Release.LAST_CLIENT);
    }

    // Binder callers run concurrently. Serialize RemoteCallbackList broadcasts and take
    // the latest snapshot here so a delayed publication cannot follow its own clear.
    private synchronized void broadcastContext() {
        String activeJson = currentActiveContextJson();
        int count = observers.beginBroadcast();
        try {
            for (int index = 0; index < count; index++) {
                try {
                    observers.getBroadcastItem(index).onContextChanged(activeJson);
                } catch (RemoteException ignored) {
                }
            }
        } finally {
            observers.finishBroadcast();
        }
    }

    private String requireAuthorizedPackage() {
        String pkg = AlphaIpcContract.verifySameSignaturePackage(this, Binder.getCallingUid(), policy);
        if (pkg == null) {
            throw new SecurityException("Unauthorized IPC caller UID " + Binder.getCallingUid());
        }
        return pkg;
    }
}
