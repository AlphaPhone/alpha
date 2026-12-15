package ai.alphacompute.ipc;

import ai.alphacompute.ipc.IAlphaBrowserPageSource;
import ai.alphacompute.ipc.IAlphaContextObserver;

interface IAlphaContextRegistry {
    void registerClient(IBinder clientToken);
    void publishContext(String view, String route, String snapshotJson, boolean sensitive, long leaseMs);
    void clearContext(String view);
    String getActiveContextJson();
    void registerContextObserver(IAlphaContextObserver observer);
    void unregisterContextObserver(IAlphaContextObserver observer);
    oneway void setForegroundAppBar(IBinder clientToken, long topSinceNanos, boolean visible);
    boolean registerBrowserVisit(IAlphaBrowserPageSource source, long resumedAtNanos);
    boolean publishBrowserContext(IAlphaBrowserPageSource source, String route, String snapshotJson, boolean sensitive, long leaseMs);
    boolean clearBrowserContext(IAlphaBrowserPageSource source, boolean release);
    boolean publishForegroundContext(IBinder token, long topSinceNanos, String view, String route, String snapshotJson, boolean sensitive, long leaseMs);
    boolean clearForegroundContext(IBinder token, long topSinceNanos, boolean release);
    oneway void setForegroundSystemSheet(IBinder clientToken, long sheetId, boolean visible);
}
