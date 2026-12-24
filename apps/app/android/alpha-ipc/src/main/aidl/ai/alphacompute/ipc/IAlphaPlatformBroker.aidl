package ai.alphacompute.ipc;

import android.os.ParcelFileDescriptor;
import ai.alphacompute.ipc.IAlphaBrowserDraftSource;
import ai.alphacompute.ipc.IAlphaCameraCaptureSource;
import ai.alphacompute.ipc.IAlphaCarrierVisit;
import ai.alphacompute.ipc.IAlphaCloudCallback;
import ai.alphacompute.ipc.IAlphaEventCallback;
import ai.alphacompute.ipc.IAlphaSavedNoteVisit;
import ai.alphacompute.ipc.IAlphaWorkflowNoticeVisit;

interface IAlphaPlatformBroker {
    void cloudRequest(
        String callId,
        String method,
        String path,
        String queryJson,
        String headersJson,
        in byte[] inlineBody,
        in ParcelFileDescriptor bodyFd,
        String expectedCredentialId,
        String expectedSessionCredentialId,
        IAlphaCloudCallback cb
    );
    String signInCall(String method, String argsJson);
    String secureStoreCall(String op, String key, String expected, String value);
    boolean setAgentGoogleConsent(boolean gmailChanges, boolean calendarEdits);
    String diagnosticsFactsJson();
    String corePluginCall(String pluginName, String method, String argsJson);
    void registerSignInObserver(IAlphaEventCallback cb);
    void unregisterSignInObserver(IAlphaEventCallback cb);
    boolean launchSiblingApp(String targetPackage, String uri, String extrasJson);
    boolean openAlphaOverlay(String entrySource, String initialQuery, boolean startVoice);
    String transcribeSavedNoteWindow(String requestId, in ParcelFileDescriptor audio, int byteCount, IAlphaSavedNoteVisit visit);
    boolean openAlphaQuickSettingsAssist();
    boolean openCameraCapture(String claim, String kind, IAlphaCameraCaptureSource source);
    void registerSpeechObserver(IAlphaEventCallback cb);
    void unregisterSpeechObserver(IAlphaEventCallback cb);
    String beginBrowserDraft(String ownerScope, long epoch);
    boolean commitBrowserDraft(String ticket, IAlphaBrowserDraftSource source);
    boolean setAgentGoogleConsentForAccount(String expectedCredentialId, boolean gmailChanges, boolean calendarEdits, boolean driveChanges);
    String workflowNoticeCall(String method, String argsJson, long expectedEpoch, IAlphaWorkflowNoticeVisit visit);
    String readCarrierSetup(boolean eidOnly, IAlphaCarrierVisit visit);
    boolean cancelCloudRequest(String callId);
}
