// spec/app/platform/index.md, "Story: Reach the phone's native capabilities"; spec/app/platform/adoption.md, "A journal of the phone that keeps its source slot's name is moved into Alpha's secure store the first time it is read, and one held only in the source store that cannot be moved is never read as empty"; spec/app/messages/sending.md, "The phone's journal imports any stored send journal, so a journaled send is read back and never sent again"
package ai.alphacompute.alphaphone;

import ai.eliza.plugins.securestore.nativeonly.NativeSecureStore;
import ai.eliza.plugins.securestore.nativeonly.SecureSlotPolicy;
import android.content.Context;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

final class AlphaSecureSlots {
 private static final SecureSlotPolicy POLICY = SecureSlotPolicy.parse(Map.of(
  "nativeOnly", List.of("action-journal", "device-execution", InboxNoticeDelivery.SLOT, AlphaImportedSms.LEDGER),
  "slots", List.of(Map.of(
   "pattern", Pattern.quote(DeviceExecutionJournal.SLOT),
   "access", "nativeOnly",
   "limit", DeviceExecutionJournal.SLOT_BYTES
  ), Map.of("pattern", Pattern.quote(InboxNoticeDelivery.SLOT), "access", "nativeOnly", "limit", 1_048_576),
   Map.of("pattern", Pattern.quote(AlphaImportedSms.LEDGER), "access", "nativeOnly", "limit", AlphaImportedSms.LEDGER_BYTES))
 ));
 private static AlphaSecureSlots shared;
 private final Context context;
 private final NativeSecureStore store;
 private final Set<String> settled = new HashSet<>();

 private AlphaSecureSlots(Context context) {
  this.context = context.getApplicationContext();
  store = new NativeSecureStore(this.context, POLICY);
 }

 static synchronized AlphaSecureSlots of(Context context) {
  if (shared == null) shared = new AlphaSecureSlots(context);
  return shared;
 }

 synchronized String read(String slot) throws Exception {
  String current = store.get(slot);
  if (settled.contains(slot) || !AlphaStoredState.JOURNALS.matcher(slot).matches()) return current;
  String stored;
  try {
   stored = AlphaStoredState.read(context, slot);
  } catch (Exception unreadable) {
   if (current == null && slot.equals(AlphaTelephony.JOURNAL_SLOT)) throw unreadable;
   stored = null;
  }
  if (stored != null && current == null && !copied(slot, stored)) return stored;
  settled.add(slot);
  if (stored == null) return current;
  try { AlphaStoredState.clear(context, slot, stored); } catch (Exception clearedOnTheNextRun) { }
  return current == null ? stored : current;
 }

 private boolean copied(String slot, String value) {
  try {
   store.set(slot, value);
   return value.equals(store.get(slot));
  } catch (Exception refused) {
   return false;
  }
 }

 synchronized void write(String slot, String value) throws Exception {
  if (value != null) {
   store.set(slot, value);
   return;
  }
  store.remove(slot);
  if (AlphaStoredState.JOURNALS.matcher(slot).matches()) AlphaStoredState.remove(context, slot);
 }
}
