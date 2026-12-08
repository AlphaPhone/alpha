package ai.alphacompute.alphaphone;

import ai.eliza.plugins.messages.ImageCapability;
import android.content.Context;

/**
 * Whether this install is Alpha Phone inside the Alpha AOSP image.
 *
 * Phone, Contacts and SMS exist only there. The decision is the shared
 * {@link ImageCapability#admitted(Context)}: a release launcher build without the test-mocks switch
 * (scripts/stage-aosp.ts refuses one), installed from a system partition (FLAG_SYSTEM; a sideloaded
 * or Play-style install never has it), with the product's provisioning (its overlay on earlier images) and the
 * image system feature {@code <package>.aosp_image} that scripts/stage-aosp.ts writes into the image
 * product. A qualifying host can reserve its native transports before the overlay is ready.
 * Telephony operations read the current image admission before accessing phone data.
 */
final class AlphaImageCapability {
 static final String UNAVAILABLE = "Phone, Contacts and Messages are available only on the Alpha Phone system image.";
 private AlphaImageCapability() {}

 static String featureName(String packageName) { return ImageCapability.featureName(packageName); }

 static boolean verified(Context context) { return AlphaImageCapabilities.IMAGE.admitted(context); }
}
