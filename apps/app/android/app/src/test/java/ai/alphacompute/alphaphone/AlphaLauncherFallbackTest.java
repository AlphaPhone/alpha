// spec/app/account/billing.md, "Coming back from the browser, giving up on it, or waiting too long for it, confirms a checkout of this sign-in with Cloud and checks the plan; the return itself changes nothing"; spec/app/shell/index.md, "Story: Move between Home and the apps"
package ai.alphacompute.alphaphone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import ai.alphacompute.alphaphone.overlay.AlphaFloatingOverlayService;
import ai.alphacompute.alphaphone.overlay.AlphaVoiceInteractionService;
import android.app.Application;
import android.content.Intent;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

/** Verifies integrated launcher fallbacks for unbound overlay Text Ask Alpha and cold Stripe billing returns. */
@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE, sdk = 35)
public final class AlphaLauncherFallbackTest {
 @After public void clearPendingOffer() {
  MainActivity.clearPendingTextAskOfferForTest();
 }

 @Test public void anExplicitAssistIntentCannotTurnTheLauncherIntoADedicatedAssistant() {
  var plugin = new AlphaSystemPlugin();
  var intent = new Intent(Intent.ACTION_ASSIST)
    .setClass(RuntimeEnvironment.getApplication(), MainActivity.class)
    .putExtra("alpha.textAsk", "untrusted").putExtra(AlphaVoiceInteractionService.EXTRA_START_VOICE, true);
  assertFalse(plugin.isAssistantLaunch(intent));
  assertFalse(plugin.isAssistantLaunch(null));
  assertFalse(plugin.isAssistantLaunch(new Intent(Intent.ACTION_MAIN)));
 }

 @Test public void unboundOverlayFallsBackToNonceVerifiedTextAsk() {
  Application app = RuntimeEnvironment.getApplication();
  assertFalse(AlphaVoiceInteractionService.showActiveOverlay(app, "sense", null, true));
  assertTrue(AlphaVoiceInteractionService.showOverlay(app, "sense", null, true));
  if (BuildConfig.ALPHA_CORE_HEADLESS) {
   boolean startedOverlayService = false;
   for (Intent service = shadowOf(app).getNextStartedService(); service != null; service = shadowOf(app).getNextStartedService()) {
    if (service.getComponent() != null
     && AlphaFloatingOverlayService.class.getName().equals(service.getComponent().getClassName())) {
     startedOverlayService = true;
     break;
    }
   }
   assertTrue("Headless core flavor must start AlphaFloatingOverlayService", startedOverlayService);
   assertNull("Headless core flavor must not launch MainActivity", shadowOf(app).getNextStartedActivity());
   return;
  }
  Intent started = shadowOf(app).getNextStartedActivity();
  assertNotNull(started);
  assertEquals("ai.alphacompute.alphaphone.TEXT_ASK", started.getAction());
  assertEquals(MainActivity.class.getName(), started.getComponent().getClassName());
  String nonce = started.getStringExtra("alpha.textAsk");
  assertNotNull(nonce);
  assertTrue(MainActivity.hasPendingTextAskOffer(nonce));
 }

 @Test public void billingReturnRelaunchesIntegratedLauncherWhenColdWithoutSuiteSettings() {
  String core = "ai.alphacompute.alphaphone";
  String settings = "ai.alphacompute.settings";
  assertEquals(settings, AlphaBillingReturnActivity.resolveReturnPackage(settings, true, false, true, core));
  assertEquals(core, AlphaBillingReturnActivity.resolveReturnPackage(settings, false, true, false, core));
  assertEquals(core, AlphaBillingReturnActivity.resolveReturnPackage(null, false, true, true, core));
  assertEquals(settings, AlphaBillingReturnActivity.resolveReturnPackage(null, false, false, true, core));
  assertEquals(core, AlphaBillingReturnActivity.resolveReturnPackage(null, false, false, false, core));
  assertEquals(core, AlphaBillingReturnActivity.resolveReturnPackage(core, true, false, false, core));
 }
}
