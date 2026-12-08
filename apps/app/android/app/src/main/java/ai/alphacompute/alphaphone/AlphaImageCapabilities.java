package ai.alphacompute.alphaphone;

import ai.eliza.plugins.messages.ImageCapability;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.pm.PackageManager;
import android.content.res.Resources;

/**
 * Alpha's inputs to the shared image admission (plugin-native-messages ImageCapability): its build
 * type (always the launcher, never test mocks) and the installed provisioning resource the Alpha image overlay sets. The decision itself is
 * shared; a provisioning capability, never an inference from HOME role or launcher flavor.
 */
final class AlphaImageCapabilities {
 private AlphaImageCapabilities(){}
 static final ImageCapability IMAGE=new ImageCapability(true,BuildConfig.DEBUG,false,
  R.bool.alpha_aosp_image_capability);
 /** A provisioned release launcher installed from a system partition (no image feature read). */
 static boolean aospImage(Context context){return IMAGE.provisioned(installed(context));}
 /** The full admission of {@code image} over the app as Android has it installed now. */
 static boolean admitted(ImageCapability image,Context context){return image.admitted(installed(context));}
 // Provisioning is necessary but not sufficient: Telecom/SMS roles remain unavailable.
 static boolean roleEnabled(String role){return "home".equals(role)||"assistant".equals(role);}
 static boolean defaultAppEnabled(Context context,String role){return "dial".equals(role)&&aospImage(context);}

 /**
  * The app's resources with the overlays Android applies to the installed package now. A process
  * started while Android re-applies the image overlay to an updated Alpha keeps the resources it
  * was bound with, without that overlay, until it ends.
  */
 private static Context installed(Context context){
  return new ContextWrapper(context){
   @Override public Resources getResources(){
    try{return getPackageManager().getResourcesForApplication(getPackageName());}
    catch(PackageManager.NameNotFoundException unreadable){throw new IllegalStateException(unreadable);}
   }
  };
 }
}
