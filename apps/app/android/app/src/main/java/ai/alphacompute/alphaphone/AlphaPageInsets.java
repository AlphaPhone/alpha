// spec/app/assistant/dock.md, "Story: Type without losing the composer"
package ai.alphacompute.alphaphone;

import android.view.View;
import androidx.core.graphics.Insets;
import androidx.core.view.WindowInsetsCompat;

/** Fits the page container above the keyboard and passes its children the remaining insets. */
public final class AlphaPageInsets {
 private AlphaPageInsets() {}

 public static WindowInsetsCompat fitKeyboard(View container, WindowInsetsCompat incoming) {
  int ime = WindowInsetsCompat.Type.ime();
  int bottom = incoming.isVisible(ime) ? incoming.getInsets(ime).bottom : 0;
  container.setPadding(container.getPaddingLeft(), container.getPaddingTop(), container.getPaddingRight(), bottom);
  return bottom == 0 ? incoming : new WindowInsetsCompat.Builder(incoming).setInsets(ime, Insets.NONE).build();
 }
}
