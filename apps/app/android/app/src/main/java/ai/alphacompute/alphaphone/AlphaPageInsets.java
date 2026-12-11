// spec/app/assistant/dock.md, "Story: Type without losing the composer"
package ai.alphacompute.alphaphone;

import android.view.View;
import android.view.ViewGroup;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

/** Fits the page container above the keyboard and passes its children the remaining insets. */
public final class AlphaPageInsets {
 private AlphaPageInsets() {}

 public static WindowInsetsCompat fitKeyboard(View container, WindowInsetsCompat incoming) {
  int ime = WindowInsetsCompat.Type.ime();
  int bottom = incoming.isVisible(ime) ? incoming.getInsets(ime).bottom : 0;
  container.setPadding(container.getPaddingLeft(), container.getPaddingTop(), container.getPaddingRight(), bottom);
  if (bottom == 0 || !(container instanceof ViewGroup group)) return incoming;
  var remaining = new WindowInsetsCompat.Builder(incoming).setInsets(ime, Insets.NONE).build();
  for (int i = 0; i < group.getChildCount(); i++) ViewCompat.dispatchApplyWindowInsets(group.getChildAt(i), remaining);
  return WindowInsetsCompat.CONSUMED;
 }
}
