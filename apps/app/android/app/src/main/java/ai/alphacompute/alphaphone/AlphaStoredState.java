// spec/app/platform/adoption.md, "The page reads the encrypted import store where it is and never writes it: it may only read one of the page's own slots, or clear it while it still holds what was read"; spec/app/platform/adoption.md, "Background work queued under an unshipped worker never runs: at every start the phone cancels that work, and only that"
package ai.alphacompute.alphaphone;

import ai.eliza.plugins.securestore.nativeonly.JsonCredentialSlots;
import android.content.Context;
import android.util.Log;
import androidx.work.WorkManager;
import java.io.File;
import java.util.List;
import java.util.regex.Pattern;

/** Encrypted slot store read in place and unshipped background work retirement. */
final class AlphaStoredState {
 private AlphaStoredState() {}

 private static final String TAG = "AlphaStoredState";
 private static final String DIRECTORY = "connection-credentials";
 private static final String KEY = "alpha.connection.aes.v1";
 private static final String DIGEST = "[a-f0-9]{64}";
 private static final String SMS_DRAFT = "sms-draft:v1:(new|thread:[1-9][0-9]{0,18})";
 private static final int MIB = 1024 * 1024;

 /** Page drafts and pending records that an area moves through `AlphaConnection`. */
 static final Pattern PAGE_SLOTS = Pattern.compile(String.join("|",
  "inbox-drafts:v1:[\\s\\S]*", "inbox-operation:v1:" + DIGEST,
  "assistant-draft:v1:" + DIGEST, "alpha-proposal:v1", "stage-session:v1",
  "workflow-draft:v1:" + DIGEST, "clock-handoff:v1:device",
  "reminder-creations:v1:device", "reminder-deletions:v1:device", "calendar-linked-sync:v1:" + DIGEST,
  "notes-draft:v1:device", "note-origins:v1:device", "notes-audio-deletions:v1:device"));

 /** Phone journals kept under their stored slot names and moved into Alpha's store when first read. */
 static final Pattern JOURNALS = Pattern.compile(String.join("|",
  "action-journal:v1:[\\s\\S]*", "sms-send-ledger:v1:device", "alpha-sms-operation:v1:[\\s\\S]*",
  "workflow-notice-delivery:v1", "workflow-approval-notices:v1", "workflow-notice-taps:v1", "workflow-notice-owner:v1"));

 /** Per-slot byte limit enforced for stored slots. */
 private static int limit(String slot) {
  if (slot.equals("sms-send-ledger:v1:device") || slot.equals("notes-audio-deletions:v1:device")) return MIB;
  if (slot.matches(SMS_DRAFT) || slot.startsWith("inbox-drafts:v1:") || slot.matches("inbox-operation:v1:" + DIGEST)) return 8 * MIB;
  if (slot.matches("calendar-linked-sync:v1:" + DIGEST)) return 4 * MIB;
  if (slot.matches("note-audio-metadata:v1:[A-Za-z0-9_-]{1,100}") || slot.equals("note-origins:v1:device")) return 512 * 1024;
  if (slot.equals("notes-records:v1:device") || slot.equals("notes-draft:v1:device")) return 32 * MIB;
  if (slot.equals("notes-trash:v1:device")) return 30 * MIB;
  if (slot.equals("notes-folders:v1:device")) return 64 * 1024;
  return 256 * 1024;
 }

 private static int retained(String slot) { return slot.equals("notes-trash:v1:device") ? 32 * MIB : limit(slot); }

 private static File directory(Context context) { return new File(context.getNoBackupFilesDir(), DIRECTORY); }

 /** The stored slot container as installed. Reading never creates its key; only Notes recordings still write in it. */
 static JsonCredentialSlots store(Context context) {
  return new JsonCredentialSlots(directory(context), KEY, AlphaStoredState::limit, AlphaStoredState::retained);
 }

 /** What the stored container holds in `slot`, or null where it holds nothing. Throws where the slot cannot be read. */
 static String read(Context context, String slot) throws Exception {
  return directory(context).isDirectory() ? store(context).read(slot) : null;
 }

 /** Clears `slot` only while it still holds `expected`; true when it was cleared. */
 static boolean clear(Context context, String slot, String expected) throws Exception {
  return directory(context).isDirectory() && store(context).compareExchange(slot, expected, null);
 }

 /** Clears `slot`, whatever it holds. */
 static void remove(Context context, String slot) throws Exception {
  if (directory(context).isDirectory()) store(context).remove(slot);
 }

 /**
  * Unshipped worker class names whose queued WorkManager requests are cancelled at startup.
  * WorkManager tags each request with its worker's class name.
  */
 static final List<String> UNSHIPPED_WORKERS = List.of("ai.alphacompute.alphaphone.HostedDeliveryWorker",
  "ai.alphacompute.alphaphone.DeletionWorker", "ai.alphacompute.alphaphone.AlphaNoteAudioPlugin$NotesTrashBackstopWorker");

 /** Cancels work queued under unshipped workers in the shared WorkManager without touching active workers. */
 static void retireWork(Context context) {
  if (context == null) return;
  WorkManager work;
  try {
   work = WorkManager.getInstance(context);
  } catch (IllegalStateException unavailable) {
   Log.w(TAG, "Skipping unshipped work retirement while WorkManager is unavailable: " + unavailable.getMessage());
   return;
  }
  for (String worker : UNSHIPPED_WORKERS) work.cancelAllWorkByTag(worker);
 }
}
