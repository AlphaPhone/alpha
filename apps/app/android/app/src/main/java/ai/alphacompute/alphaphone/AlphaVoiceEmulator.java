package ai.alphacompute.alphaphone;

import android.os.Build;
import java.util.Locale;

/**
 * Emulator detection and full-duplex echo-cancellation capability policy.
 * Android emulators ship without a hardware AcousticEchoCanceler HAL effect
 * and have no physical speaker-to-mic loopback when using virtual audio feeds.
 */
final class AlphaVoiceEmulator {
 private AlphaVoiceEmulator() {}

 static boolean isEmulator() {
  return isEmulatorProps(
   Build.FINGERPRINT,
   Build.MODEL,
   Build.PRODUCT,
   Build.HARDWARE,
   Build.BRAND,
   Build.DEVICE
  );
 }

 static boolean isEmulatorProps(
  String fingerprint,
  String model,
  String product,
  String hardware,
  String brand,
  String device
 ) {
  String fp = lower(fingerprint);
  String mdl = lower(model);
  String prod = lower(product);
  String hw = lower(hardware);
  String br = lower(brand);
  String dev = lower(device);
  return fp.startsWith("generic")
   || fp.startsWith("unknown")
   || fp.contains("emulator")
   || fp.contains("sdk_gphone")
   || fp.contains("sdk_phone")
   || mdl.contains("google_sdk")
   || mdl.contains("emulator")
   || mdl.contains("android sdk built for")
   || prod.contains("sdk_gphone")
   || prod.contains("sdk_phone")
   || prod.contains("emulator")
   || prod.contains("vbox86p")
   || hw.contains("goldfish")
   || hw.contains("ranchu")
   || dev.startsWith("emu64")
   || dev.startsWith("generic")
   || (br.startsWith("generic") && dev.startsWith("generic"));
 }

 static boolean effectiveEchoCancelled(boolean hardwareAec, boolean emulator, boolean debugFeedActive) {
  return hardwareAec || (BuildConfig.DEBUG && (emulator || debugFeedActive));
 }

 private static String lower(String value) {
  return value == null ? "" : value.toLowerCase(Locale.ROOT);
 }
}
