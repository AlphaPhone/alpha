package ai.alphacompute.alphaphone;

import ai.eliza.plugins.passwords.PasswordSurfaces;
import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import java.security.SecureRandom;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;

/** Keeps the enrolled phone’s generated key in the native credential store. */
@CapacitorPlugin(name="AlphaMediaEnrollment")
public final class AlphaMediaEnrollmentPlugin extends Plugin {
 private static final Pattern SLOT = Pattern.compile("device:[a-f0-9]{64}");
 private static final Pattern KEY = Pattern.compile("[a-f0-9]{64}");
 private static final String ENROLLED_PREFS = "alpha-media-enrollment";
 private static final String ENROLLED_SLOTS_KEY = "slots";
 private static final int MAX_ENROLLED_SLOTS = 8;
 private static final Object LOCK = new Object();
 private final ExecutorService worker = Executors.newSingleThreadExecutor();

 private boolean enrollmentAdmitted() {
  return AlphaDevicePlugin.shareForeground(getActivity()) && !PasswordSurfaces.visible();
 }

 public static boolean validSlot(String slot) {
  return slot != null && SLOT.matcher(slot).matches();
 }

 public static final class EnrollmentLimit extends Exception {
  private EnrollmentLimit() { super("Too many enrolled devices on this phone."); }
 }

 /** An owner review must never enroll a new installation or change the tracked slots. */
 public static String existingKeyForSlot(Context context, String slot) throws Exception {
  if (!validSlot(slot)) return null;
  synchronized (LOCK) {
   String kept = AlphaSecureSlots.of(context).read(slot);
   if (kept == null) return null;
   Object key = new JSObject(kept).opt("key");
   return key instanceof String value && KEY.matcher(value).matches() ? value : null;
  }
 }

 /** Reads or creates the installation key in the store shared by Alpha's admitted surfaces. */
 public static String keyForSlot(Context context, String slot) throws Exception {
  if (!validSlot(slot)) throw new IllegalArgumentException("Invalid device identity.");
  synchronized (LOCK) {
   AlphaSecureSlots slots = AlphaSecureSlots.of(context);
   SharedPreferences prefs = context.getSharedPreferences(ENROLLED_PREFS, Context.MODE_PRIVATE);
   Set<String> tracked = new HashSet<>(prefs.getStringSet(ENROLLED_SLOTS_KEY, Set.of()));
   String kept = slots.read(slot);
   String key;
   if (kept == null) {
    if (!tracked.contains(slot) && tracked.size() >= MAX_ENROLLED_SLOTS) throw new EnrollmentLimit();
    byte[] bytes = new byte[32];
    new SecureRandom().nextBytes(bytes);
    StringBuilder hex = new StringBuilder(64);
    for (byte value : bytes) hex.append(Character.forDigit((value & 0xff) >>> 4, 16)).append(Character.forDigit(value & 15, 16));
    key = hex.toString();
    String written = new JSObject().put("key", key).toString();
    slots.write(slot, written);
    if (!written.equals(slots.read(slot))) throw new IllegalStateException();
   } else {
    key = new JSObject(kept).getString("key");
   }
   if (tracked.add(slot)) prefs.edit().putStringSet(ENROLLED_SLOTS_KEY, tracked).apply();
   if (key == null || !KEY.matcher(key).matches()) throw new IllegalStateException();
   return key;
  }
 }

 @PluginMethod public void enrollmentKey(PluginCall call) {
  String slot = call.getString("slot", "");
  if (!validSlot(slot)) { call.reject("Invalid device identity."); return; }
  if (!enrollmentAdmitted()) { call.reject("Open and unlock Alpha before accessing device enrollment."); return; }
  PluginWorkers.submit(worker, () -> {
   try {
    if (!enrollmentAdmitted()) { call.reject("Open and unlock Alpha before accessing device enrollment."); return; }
    String key = keyForSlot(getContext(), slot);
    if (!enrollmentAdmitted()) { call.reject("Open and unlock Alpha before accessing device enrollment."); return; }
    call.resolve(new JSObject().put("key", key));
   } catch (EnrollmentLimit limit) {
    call.reject(limit.getMessage());
   } catch (Exception unavailable) {
    call.reject("The enrolled phone is unavailable.");
   }
  }, () -> call.reject("The enrolled phone is unavailable."));
 }

 @PluginMethod public void authority(PluginCall call) {
  Activity activity = getActivity();
  if (activity == null) { call.resolve(new JSObject().put("active", false)); return; }
  activity.runOnUiThread(() -> call.resolve(new JSObject().put("active", AlphaDevicePlugin.shareForeground(activity))));
 }

 @Override protected void handleOnDestroy() {
  worker.shutdown();
  super.handleOnDestroy();
 }
}
