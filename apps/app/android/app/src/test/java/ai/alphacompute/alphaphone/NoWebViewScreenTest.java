// spec/app/startup/recovery.md, "Story: See that something went wrong, and get out of it"
package ai.alphacompute.alphaphone;

import static android.provider.Settings.ACTION_HOME_SETTINGS;
import static android.provider.Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS;
import static android.provider.Settings.ACTION_SETTINGS;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.app.KeyguardManager;
import android.app.role.RoleManager;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.os.UserManager;
import android.view.View;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE, sdk = 35)
public final class NoWebViewScreenTest {
 public static final class Host extends MainActivity {
  final List<String> attempts = new ArrayList<>();
  String opens;
  boolean focused = true;
  boolean assistant;

  @Override boolean isForegroundFocused() { return focused; }
  @Override boolean isAssistantSurface() { return assistant; }
  @Override public void startActivity(Intent intent) {
   assertTrue((intent.getFlags() & Intent.FLAG_ACTIVITY_NEW_TASK) != 0);
   attempts.add(intent.getAction());
   if (!intent.getAction().equals(opens)) throw new ActivityNotFoundException();
  }
 }

 private static List<View> visible(View page, String words) {
  var found = new ArrayList<View>();
  page.findViewsWithText(found, words, View.FIND_VIEWS_WITH_TEXT);
  return found.stream().filter(view -> view.getVisibility() == View.VISIBLE).toList();
 }

 @Test public void missingProviderNeverReloadsAndOnlyTheUnlockedLauncherCanSwitch() {
  Host home = Robolectric.buildActivity(Host.class).get();
  var roles = shadowOf(home.getSystemService(RoleManager.class));
  var lock = shadowOf(home.getSystemService(KeyguardManager.class));
  shadowOf(home.getSystemService(UserManager.class)).setUserUnlocked(true);
  lock.setIsDeviceLocked(false);
  roles.addAvailableRole(RoleManager.ROLE_HOME);
  NoWebViewScreen screen = new NoWebViewScreen(home);
  assertTrue(home.attempts.isEmpty());
  assertTrue(visible(screen, "Reload").isEmpty());
  assertTrue(visible(screen, "Switch Home").isEmpty());
  assertEquals(1, visible(screen, "WebView is unavailable").size());
  assertTrue(visible(screen, "Failed to start").isEmpty());
  visible(screen, "Diagnostics").get(0).performClick();
  TextView detail = (TextView) visible(screen, "Failed to start").get(0);
  assertEquals("Failed to start\nAlpha " + BuildConfig.VERSION_NAME + "\nAndroid", detail.getText().toString());

  roles.addHeldRole(RoleManager.ROLE_HOME);
  screen.refresh();
  View change = visible(screen, "Switch Home").get(0);
  assertTrue(home.attempts.isEmpty());
  roles.removeHeldRole(RoleManager.ROLE_HOME);
  change.performClick();
  assertTrue(home.attempts.isEmpty());
  assertTrue(visible(screen, "Switch Home").isEmpty());
  roles.addHeldRole(RoleManager.ROLE_HOME);
  screen.refresh();
  lock.setIsDeviceLocked(true);
  change.performClick();
  assertTrue(home.attempts.isEmpty());
  lock.setIsDeviceLocked(false);
  home.assistant = true;
  screen.refresh();
  assertTrue(visible(screen, "Switch Home").isEmpty());
  home.assistant = false;
  home.focused = false;
  screen.refresh();
  assertTrue(visible(screen, "Switch Home").isEmpty());

  home.focused = true;
  screen.refresh();
  change.performClick();
  assertEquals(List.of(ACTION_HOME_SETTINGS, ACTION_MANAGE_DEFAULT_APPS_SETTINGS, ACTION_SETTINGS), home.attempts);
  assertEquals(1, visible(screen, "Couldn't open").size());
  home.attempts.clear();
  home.opens = ACTION_MANAGE_DEFAULT_APPS_SETTINGS;
  change.performClick();
  assertEquals(List.of(ACTION_HOME_SETTINGS, ACTION_MANAGE_DEFAULT_APPS_SETTINGS), home.attempts);
  assertTrue(visible(screen, "Couldn't open").isEmpty());
 }
}
