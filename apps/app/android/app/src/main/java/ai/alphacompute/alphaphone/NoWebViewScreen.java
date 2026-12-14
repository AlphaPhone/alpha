// spec/app/startup/recovery.md, "A phone without Android's WebView says so, is recorded, and is never rebuilt"
package ai.alphacompute.alphaphone;

import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

final class NoWebViewScreen extends ScrollView {
 private final MainActivity home;
 private final Button change;
 private final TextView problem;

 NoWebViewScreen(MainActivity home) {
  super(home);
  this.home = home;
  setFitsSystemWindows(true);
  setFillViewport(true);
  setFilterTouchesWhenObscured(true);
  LinearLayout panel = new LinearLayout(home);
  panel.setOrientation(LinearLayout.VERTICAL);
  panel.setGravity(Gravity.CENTER);
  int space = Math.round(24 * getResources().getDisplayMetrics().density);
  panel.setPadding(space, space, space, space);
  addView(panel);
  TextView title = line(panel, "Something went wrong");
  title.setAccessibilityHeading(true);
  title.setTextSize(26);
  line(panel, "WebView is unavailable on this phone.").setPadding(0, space, 0, space);
  change = button(panel, "Switch Home");
  problem = line(panel, "Couldn't open Android's Home settings");
  problem.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
  problem.setVisibility(GONE);
  change.setOnClickListener(view -> switchHome());
  Button diagnostics = button(panel, "Diagnostics");
  TextView detail = line(panel, "Failed to start\nAlpha " + BuildConfig.VERSION_NAME + "\nAndroid");
  detail.setVisibility(GONE);
  diagnostics.setOnClickListener(view -> detail.setVisibility(detail.getVisibility() == VISIBLE ? GONE : VISIBLE));
  refresh();
 }

 void refresh() {
  boolean allowed = AlphaDevicePlugin.mayRecoverHome(home);
  change.setVisibility(allowed ? VISIBLE : GONE);
  if (!allowed) problem.setVisibility(GONE);
 }

 private void switchHome() {
  problem.setVisibility(GONE);
  for (String route : new String[]{"Chooser", "DefaultApps", "AndroidSettings"}) {
   if (AlphaDevicePlugin.tryHomeRecovery(home, route)) return;
  }
  refresh();
  if (change.getVisibility() == VISIBLE) problem.setVisibility(VISIBLE);
 }

 private TextView line(LinearLayout panel, String label) {
  TextView text = new TextView(home);
  text.setGravity(Gravity.CENTER);
  text.setTextSize(18);
  text.setText(label);
  panel.addView(text);
  return text;
 }

 private Button button(LinearLayout panel, String label) {
  Button button = new Button(home);
  button.setAllCaps(false);
  button.setText(label);
  panel.addView(button);
  return button;
 }
}
