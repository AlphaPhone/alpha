// spec/app/slack/index.md, "Story: Sign in to Slack through my agent"; spec/app/telegram/index.md, "Story: Sign in to Telegram through my agent"
package ai.alphacompute.alphaphone;

import ai.eliza.plugins.securestore.nativeonly.SecureSlotPolicy.Caller;
import ai.eliza.plugins.securestore.nativeonly.SecureSlots;
import android.content.Context;

final class StoredMessagingGrants {
 private static final String STORED_SLOT = "messaging-sessions:v1";

 private StoredMessagingGrants() {}

 static void erase(Context context) {
  try {
   SecureSlots slots = SecureSlots.forHost(context);
   if (slots.read(Caller.RendererCaller, STORED_SLOT) instanceof SecureSlots.Present previous) {
    slots.compareAndExchange(Caller.RendererCaller, STORED_SLOT, previous.value(), null);
   }
  } catch (RuntimeException unavailable) {
   return;
  }
 }
}
