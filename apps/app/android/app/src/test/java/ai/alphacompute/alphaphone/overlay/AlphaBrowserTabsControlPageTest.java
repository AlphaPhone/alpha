package ai.alphacompute.alphaphone.overlay;

import ai.alphacompute.alphaphone.AlphaAgentService;
import ai.alphacompute.ipc.AlphaIpcContract;
import ai.alphacompute.ipc.IAlphaActionCallback;
import ai.alphacompute.ipc.IAlphaBrowserPageReply;
import ai.alphacompute.ipc.IAlphaBrowserPageSource;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import android.os.RemoteException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONObject;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowBinder;

/** Unit tests for AlphaBrowserTabs.controlPage IPC validation, security gates, and HITL handoff parsing. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public final class AlphaBrowserTabsControlPageTest {

    @Test
    public void sanitizeControlCommandAllowlistsSubactionsAndStripsHostAuthority() throws Exception {
        JSONObject valid = AlphaBrowserTabs.sanitizeControlCommand(new JSONObject()
            .put("subaction", "click")
            .put("documentId", "doc-1")
            .put("snapshotId", "snap-1")
            .put("nodeId", "n-1")
            .put("taskPolicy", new JSONObject().put("origin", "https://evil.test"))
            .put("commitGrant", new JSONObject().put("grantId", "forged"))
            .put("answerBy", 999999999999L));
        Assert.assertNotNull(valid);
        Assert.assertEquals("click", valid.getString("subaction"));
        Assert.assertFalse(valid.has("taskPolicy"));
        Assert.assertFalse(valid.has("commitGrant"));
        Assert.assertFalse(valid.has("answerBy"));

        Assert.assertNull(AlphaBrowserTabs.sanitizeControlCommand(
            new JSONObject().put("subaction", "native-history")));
        Assert.assertNull(AlphaBrowserTabs.sanitizeControlCommand(
            new JSONObject().put("subaction", "eval")));
    }

    @Test
    public void parseLivePageVisitAcceptsOnlyNonSensitiveNativeBrowserPages() throws Exception {
        StubSource source = new StubSource();
        String validJson = new JSONObject()
            .put("packageName", AlphaIpcContract.NATIVE_BROWSER_PACKAGE)
            .put("sensitive", false)
            .put("snapshot", new JSONObject()
                .put("screen", "page")
                .put("sensitive", false)
                .put("browserPage", new JSONObject()
                    .put("tabId", "tab-42")
                    .put("revision", "7")))
            .toString();
        AlphaBrowserTabs.LivePageVisit visit = AlphaBrowserTabs.parseLivePageVisit(source, validJson);
        Assert.assertNotNull(visit);
        Assert.assertEquals("tab-42", visit.tabId());
        Assert.assertEquals("7", visit.revision());

        String sensitiveJson = new JSONObject()
            .put("packageName", AlphaIpcContract.NATIVE_BROWSER_PACKAGE)
            .put("sensitive", true)
            .put("snapshot", new JSONObject().put("screen", "private-tab").put("sensitive", true))
            .toString();
        Assert.assertNull(AlphaBrowserTabs.parseLivePageVisit(source, sensitiveJson));

        String otherPkgJson = new JSONObject()
            .put("packageName", "com.android.chrome")
            .put("sensitive", false)
            .toString();
        Assert.assertNull(AlphaBrowserTabs.parseLivePageVisit(source, otherPkgJson));
    }

    @Test
    public void controlPageVerifiesSignedBrowserCallerAndPropagatesSnapshotAndHandoffs() throws Exception {
        Context app = RuntimeEnvironment.getApplication();
        Signature sameSig = new Signature(new byte[] {1, 2, 3, 4});
        installSignedPackage(app, app.getPackageName(), sameSig, android.os.Process.myUid());
        installSignedPackage(app, AlphaIpcContract.NATIVE_BROWSER_PACKAGE, sameSig, 22011);

        AlphaAgentService.Session owner = new AlphaAgentService.Session(9L, "a".repeat(64));
        AtomicReference<String> receivedCommand = new AtomicReference<>();
        StubSource source = new StubSource() {
            @Override
            public void controlPage(
                String ownerScope, long epoch, long deadlineMs, String ticket,
                String tabId, String revision, String commandJson, IAlphaActionCallback reply
            ) throws RemoteException {
                receivedCommand.set(commandJson);
                ShadowBinder.setCallingUid(22011);
                if (commandJson.contains("\"snapshot\"")) {
                    reply.onResult(ticket, true,
                        "{\"documentId\":\"doc-9\",\"result\":{\"snapshotId\":\"snap-9\",\"url\":\"https://example.com/\"}}",
                        null);
                } else {
                    reply.onResult(ticket, false,
                        "{\"handoff\":\"NeedsCommitApproval\",\"label\":\"Confirm purchase\"}",
                        "NeedsCommitApproval");
                }
            }
        };

        ExecutorService bg = Executors.newSingleThreadExecutor();
        try {
            AlphaBrowserTabs.PageControlResult snap = bg.submit(() -> AlphaBrowserTabs.controlPage(
                app, owner, () -> true, source, "tab-1", "3",
                new JSONObject().put("subaction", "snapshot").put("structuredRegions", true),
                1_000L
            )).get();
            Assert.assertTrue(snap.ok());
            Assert.assertNotNull(snap.data());
            Assert.assertEquals("doc-9", snap.data().getString("documentId"));
            Assert.assertNull(snap.handoff());
            Assert.assertTrue(receivedCommand.get().contains("\"snapshot\""));

            AlphaBrowserTabs.PageControlResult handoff = bg.submit(() -> AlphaBrowserTabs.controlPage(
                app, owner, () -> true, source, "tab-1", "3",
                new JSONObject().put("subaction", "click")
                    .put("documentId", "doc-9")
                    .put("snapshotId", "snap-9")
                    .put("nodeId", "buy-btn"),
                1_000L
            )).get();
            Assert.assertFalse(handoff.ok());
            Assert.assertEquals("NeedsCommitApproval", handoff.handoff());
            Assert.assertEquals("NeedsCommitApproval", handoff.errorCode());

            // Verify payment detail JSON and explicit JSON null message are parsed without literal "null" coercion.
            AlphaBrowserTabs.PageControlResult paymentDetail = AlphaBrowserTabs.parseControlCallback(
                false,
                "{\"handoff\":\"NeedsCommitApproval\",\"category\":\"payment\",\"label\":\"Place order\",\"message\":null}",
                "NeedsCommitApproval"
            );
            Assert.assertFalse(paymentDetail.ok());
            Assert.assertEquals("NeedsCommitApproval", paymentDetail.handoff());
            Assert.assertNotNull(paymentDetail.data());
            Assert.assertEquals("payment", paymentDetail.data().optString("category"));
            Assert.assertNull("Explicit JSON null message must stay null, not \"null\"", paymentDetail.message());
        } finally {
            bg.shutdownNow();
        }
    }

    @SuppressWarnings("deprecation")
    private static void installSignedPackage(Context app, String packageName, Signature signature, int uid) {
        var packages = Shadows.shadowOf(app.getPackageManager());
        PackageInfo info = packageName.equals(app.getPackageName())
            ? packages.getInternalMutablePackageInfo(packageName)
            : new PackageInfo();
        info.packageName = packageName;
        if (info.applicationInfo == null) info.applicationInfo = new ApplicationInfo();
        info.applicationInfo.packageName = packageName;
        info.applicationInfo.uid = uid;
        info.signatures = new Signature[] {signature};
        info.signingInfo = new SigningInfo();
        Shadows.shadowOf(info.signingInfo).setSignatures(info.signatures);
        if (!packageName.equals(app.getPackageName())) {
            packages.installPackage(info);
            packages.setPackagesForUid(uid, packageName);
        }
    }

    private static class StubSource extends IAlphaBrowserPageSource.Stub {
        @Override public void readPage(String owner, long epoch, String tab, String revision, String url,
            IAlphaBrowserPageReply reply) {}
        @Override public void bindTabs(String owner, long epoch, long deadlineMs, String ticket, String tab,
            String revision, IAlphaActionCallback reply) {}
        @Override public void changeTab(long deadlineMs, String ticket, String operation, String target,
            boolean privateTab, boolean commit, IAlphaActionCallback reply) {}
        @Override public void controlPage(String owner, long epoch, long deadlineMs, String ticket, String tabId,
            String revision, String commandJson, IAlphaActionCallback reply) throws RemoteException {}
    }
}
