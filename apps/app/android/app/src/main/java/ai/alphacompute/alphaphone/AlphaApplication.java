// spec/agent/index.md, "Story: Run Alpha's agent on the phone"; spec/app/platform/index.md, "Story: Hear what my agent tells me on my phone"; spec/app/platform/adoption.md, "Background work the earlier Alpha queued under a worker this Alpha does not ship never runs: at every start the phone cancels that work, and only that"; spec/app/shell/index.md, "Phone and Messages exist only on an Alpha image, and Contacts only where that image admits it"
package ai.alphacompute.alphaphone;

import ai.alphacompute.localllm.AlphaLocalInferenceHost;
import ai.eliza.os.agent.AgentService;
import ai.eliza.plugins.signin.CredentialPolicy.Notice;
import ai.eliza.plugins.signin.CredentialReader;
import ai.eliza.plugins.signin.DeviceCustody;
import android.app.Application;

public final class AlphaApplication extends Application {
 private CredentialReader.Subscription listening;

 @Override protected void attachBaseContext(android.content.Context base) {
  super.attachBaseContext(base);
  AlphaResetPlugin.RESET.admitBeforeStartup(base, getProcessName());
  if (!android.os.Process.isIsolated() && !AlphaResetPlugin.RESET.isRecoveryProcess(base, getProcessName())) LauncherUpdateCoordinator.configureOnBoot(base);
 }

 @Override public void onCreate() {
  super.onCreate();
  if (android.os.Process.isIsolated() || AlphaResetPlugin.RESET.isRecoveryProcess(this, getProcessName())) return;
  boolean main = getPackageName().equals(getProcessName());
  if (main) AlphaTelephonyRoles.follow(this, AlphaImageCapabilities.IMAGE);
  if (main) AlphaEarlier.retireWork(this);
  if (main) LauncherUpdateScheduler.ensureScheduled(this);
  if (main) AlphaLegacyAgentArchive.putBack(this);
  if (main) LegacyMessagingGrants.erase(this);
  AlphaAgentCredentials credentials = new AlphaAgentCredentials(this);
  AgentService.useCredentials(DeviceCustody.agentCredentials(this, BuildConfig.CLOUD_API_ORIGIN));
  if (main) AgentService.useGoogleBroker(DeviceCustody.googleBroker(this, BuildConfig.CLOUD_API_ORIGIN));
  CredentialReader reader = credentials.reader();
  HostedDigestDelivery digests = main ? HostedDigestDelivery.start(this, reader) : null;
  InboxNoticeDelivery inbox = main ? InboxNoticeDelivery.get(this) : null;
  if (inbox != null) inbox.resume();
  listening = reader.listen(notice -> {
   if (main) AlphaNotificationOwner.observe(this, reader, notice);
   if (main) AlphaAgentNoticesPlugin.observe(this, reader, notice);
   if (digests != null) digests.custodyChanged(notice);
   if (inbox != null && (notice instanceof Notice.Announce || notice instanceof Notice.SignedOutNotice || notice instanceof Notice.ExpiredNotice)) inbox.resume();
   if (AlphaAgentService.shouldUseLocalRunner(this)) {
    AgentService.stop(this);
   } else {
    AlphaLocalAgentRunner.shared(this).stop();
    AgentService.credentialChanged(this);
   }
  });
  if (main) AlphaNotificationOwner.observe(this, reader, null);
  if (main) AlphaAgentNoticesPlugin.observe(this, reader, null);
  if (main && BuildConfig.ALPHA_CORE_HEADLESS) {
   ai.alphacompute.alphaphone.overlay.AlphaFloatingOverlayController.shared(this);
   ai.alphacompute.alphaphone.headless.AlphaHeadlessWidgetSync.shared(this).start();
  }
  AlphaNotificationChannels.describe(this);
 }

 @Override public void onTrimMemory(int level) {
  super.onTrimMemory(level);
  String processName = getProcessName();
  if (!android.os.Process.isIsolated()
   && !AlphaResetPlugin.RESET.isRecoveryProcess(this, processName)
   && (processName == null || processName.isEmpty() || getPackageName().equals(processName))) {
   if (AlphaLocalInferenceHost.shared(this).onTrimMemory(level)) {
    AlphaAgentService.releaseSpeechForMemoryPressure("trim_memory_" + level);
   }
  }
 }
}
