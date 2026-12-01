// spec/app/slack/index.md, "Story: Sign in to Slack again now that my agent holds it"; spec/app/telegram/index.md, "Story: Sign in to Telegram again now that my agent holds it"
package ai.alphacompute.alphaphone;

import ai.eliza.plugins.securestore.nativeonly.SecureSlotPolicy.Caller;
import ai.eliza.plugins.securestore.nativeonly.SecureSlots;
import android.content.Context;

final class LegacyMessagingGrants {
 private static final String LEGACY = "messaging-sessions:v1";

 private LegacyMessagingGrants() {}

 static void erase(Context context) {
  try {
   SecureSlots slots = SecureSlots.forHost(context);
   if (slots.read(Caller.RendererCaller, LEGACY) instanceof SecureSlots.Present previous) {
    slots.compareAndExchange(Caller.RendererCaller, LEGACY, previous.value(), null);
   }
  } catch (RuntimeException unavailable) {
   return;
  }
 }
}
