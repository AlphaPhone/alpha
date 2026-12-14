package ai.alphacompute.alphaphone;

import ai.alphacompute.ipc.AlphaDialHandoff;
import ai.eliza.plugins.phone.TelecomDial;
import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * ACTION_DIAL for the dialer role on the Alpha AOSP image (forked from the shared
 * TelecomDialPadActivity, plugin-native-phone at elizaOS pin 1803ea88; enabled only on the verified
 * image). It answers ACTION_DIAL (with or without a tel: number) and fills the number; a number from
 * another app is shown for review, and only the owner's Call press places it. The call goes to Telecom
 * through the shared {@link TelecomDial#originate}, which also owns emergency routing. Nothing is
 * dialed without that press.
 */
public final class AlphaDialPadActivity extends Activity {
 static final String TITLE = "Alpha Phone";
 static final String ENTER_NUMBER = "Enter a phone number.", CALLING = "Calling… Android shows the call.",
  REFUSED = "Android didn’t let Alpha place this call. Make Alpha your phone app, or use another phone app.",
  UNAVAILABLE = "This phone can’t place calls right now.";

 private EditText number;
 private TextView notice;

 private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }

 @Override protected void onCreate(Bundle state) {
  super.onCreate(state);
  if (AlphaTelephonyRoles.handedToNativeApps(this)) { finish(); return; }
  LinearLayout content = new LinearLayout(this);
  content.setOrientation(LinearLayout.VERTICAL);
  content.setGravity(Gravity.CENTER_HORIZONTAL);
  content.setPadding(dp(24), dp(32), dp(24), dp(32));
  ScrollView scroll = new ScrollView(this);
  scroll.setFillViewport(true);
  scroll.addView(content);
  scroll.setOnApplyWindowInsetsListener((view, insets) -> {
   view.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(), insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
   return insets;
  });
  TextView heading = new TextView(this);
  heading.setText(TITLE); heading.setTextSize(18); heading.setGravity(Gravity.CENTER);
  content.addView(heading);
  number = new EditText(this);
  number.setInputType(InputType.TYPE_CLASS_PHONE);
  number.setTextSize(30); number.setGravity(Gravity.CENTER);
  number.setContentDescription("Phone number");
  content.addView(number, new LinearLayout.LayoutParams(-1, -2));
  for (String digits : new String[] { "123", "456", "789", "*0#" }) {
   LinearLayout row = new LinearLayout(this);
   for (char digit : digits.toCharArray()) {
    Button key = new Button(this);
    key.setText(String.valueOf(digit)); key.setTextSize(24); key.setAllCaps(false);
    key.setOnClickListener(view -> number.getText().insert(Math.max(0, number.getSelectionStart()), String.valueOf(digit)));
    row.addView(key, new LinearLayout.LayoutParams(0, dp(64), 1));
   }
   content.addView(row, new LinearLayout.LayoutParams(-1, -2));
  }
  Button call = new Button(this);
  call.setText("Call"); call.setAllCaps(false); call.setTextColor(Color.WHITE); call.setBackgroundColor(Color.rgb(24, 128, 56));
  call.setMinHeight(dp(56));
  // An overlay must not be able to steer the Call press.
  call.setFilterTouchesWhenObscured(true);
  call.setOnClickListener(view -> place());
  content.addView(call, new LinearLayout.LayoutParams(-1, -2));
  notice = new TextView(this);
  notice.setGravity(Gravity.CENTER); notice.setPadding(dp(8), dp(12), dp(8), dp(12));
  content.addView(notice);
  setContentView(scroll);
  accept(getIntent());
 }

 @Override protected void onNewIntent(Intent intent) {
  super.onNewIntent(intent);
  if (AlphaTelephonyRoles.handedToNativeApps(this)) { finish(); return; }
  setIntent(intent);
  accept(intent);
 }

 // spec/app/phone/index.md, "A number handed to Phone opens the keypad with it filled in, and never dials"
 static String suppliedNumber(Intent intent) {
  if (intent == null || !Intent.ACTION_DIAL.equals(intent.getAction())) return null;
  Uri data = intent.getData();
  if (data == null) return "";
  if (!"tel".equalsIgnoreCase(data.getScheme()) || data.getEncodedFragment() != null) return null;
  String part = data.getEncodedSchemeSpecificPart();
  if (part == null || part.isEmpty()) return "";
  String value = AlphaDialHandoff.fromEncodedPart(part);
  return isCallable(value) ? value : null;
 }

 private void accept(Intent intent) {
  String supplied = suppliedNumber(intent);
  number.setText(supplied == null ? "" : supplied);
  number.setSelection(number.getText().length());
  notice.setText(supplied == null ? "Couldn’t open this number. Check it and try again." : "");
 }

 private static boolean isCallable(String value) {
  return value.matches("\\+?[0-9*#]+");
 }

 static String callableNumber(String typed) {
  String value = AlphaDialHandoff.dialText(typed);
  return isCallable(value) ? value : "";
 }

 private void place() {
  String value = callableNumber(number.getText().toString());
  if (value.isEmpty()) { notice.setText(ENTER_NUMBER); return; }
  switch (TelecomDial.originate(this, Uri.fromParts("tel", value, null))) {
   case PLACED: notice.setText(CALLING); break;
   case REFUSED: notice.setText(REFUSED); break;
   default: notice.setText(UNAVAILABLE);
  }
 }
}
