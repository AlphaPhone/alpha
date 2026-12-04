package ai.alphacompute.alphaphone.browser;

import android.app.Dialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Alpha-styled bottom-anchored native Android sheet replacing stock centered platform dialogs
 * for WebView-owned browser prompts and downloads. Follows Alpha's light and dark design tokens
 * (rounded top corners, grab handle, full-width pill action buttons) with zero external theme
 * dependencies so it works in both the launcher Activity and Robolectric unit tests.
 */
public final class AlphaBottomSheet extends Dialog {
  private final TextView messageView;
  private final Button positiveButton;
  private final Button negativeButton;
  private final Button neutralButton;

  private AlphaBottomSheet(
      Context context,
      TextView messageView,
      Button positiveButton,
      Button negativeButton,
      Button neutralButton) {
    super(context);
    this.messageView = messageView;
    this.positiveButton = positiveButton;
    this.negativeButton = negativeButton;
    this.neutralButton = neutralButton;
  }

  /** Updates the sheet's body message in place while the sheet is open. */
  public void setMessage(CharSequence text) {
    if (messageView == null) return;
    if (text == null || text.length() == 0) {
      messageView.setText("");
      messageView.setVisibility(View.GONE);
    } else {
      messageView.setText(text);
      messageView.setVisibility(View.VISIBLE);
    }
  }

  /** Returns the sheet's current message text, or an empty string if none is set. */
  public CharSequence getMessage() {
    return messageView == null ? "" : messageView.getText();
  }

  /** The primary action button, or null if none was configured. */
  public Button getPositiveButton() {
    return positiveButton;
  }

  /** The secondary/cancel action button, or null if none was configured. */
  public Button getNegativeButton() {
    return negativeButton;
  }

  /** The optional neutral action button, or null if none was configured. */
  public Button getNeutralButton() {
    return neutralButton;
  }

  /** Fluent builder producing an Alpha-styled bottom-anchored {@link AlphaBottomSheet}. */
  public static final class Builder {
    private final Context context;
    private CharSequence title;
    private CharSequence message;
    private View customView;
    private CharSequence positiveLabel;
    private DialogInterface.OnClickListener positiveListener;
    private CharSequence negativeLabel;
    private DialogInterface.OnClickListener negativeListener;
    private CharSequence neutralLabel;
    private DialogInterface.OnClickListener neutralListener;
    private DialogInterface.OnCancelListener cancelListener;

    public Builder(Context context) {
      this.context = context;
    }

    public Builder setTitle(CharSequence title) {
      this.title = title;
      return this;
    }

    public Builder setMessage(CharSequence message) {
      this.message = message;
      return this;
    }

    public Builder setView(View view) {
      this.customView = view;
      return this;
    }

    public Builder setPositiveButton(CharSequence label, DialogInterface.OnClickListener listener) {
      this.positiveLabel = label;
      this.positiveListener = listener;
      return this;
    }

    public Builder setNegativeButton(CharSequence label, DialogInterface.OnClickListener listener) {
      this.negativeLabel = label;
      this.negativeListener = listener;
      return this;
    }

    public Builder setNeutralButton(CharSequence label, DialogInterface.OnClickListener listener) {
      this.neutralLabel = label;
      this.neutralListener = listener;
      return this;
    }

    public Builder setOnCancelListener(DialogInterface.OnCancelListener listener) {
      this.cancelListener = listener;
      return this;
    }

    public AlphaBottomSheet create() {
      boolean night = (context.getResources().getConfiguration().uiMode
          & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
      int surfaceColor = night ? Color.parseColor("#0B0B0B") : Color.parseColor("#FFFFFF");
      int borderColor = night ? Color.parseColor("#262626") : Color.parseColor("#E3E3E3");
      int fgColor = night ? Color.parseColor("#FFFFFF") : Color.parseColor("#000000");
      int mutedFgColor = night ? Color.parseColor("#8F8F8F") : Color.parseColor("#666666");
      int handleColor = night ? 0x738F8F8F : 0x73666666;
      int primaryBg = night ? Color.parseColor("#8A93FF") : Color.parseColor("#0000FF");
      int primaryFg = night ? Color.parseColor("#000000") : Color.parseColor("#FFFFFF");
      int secondaryBg = night ? Color.parseColor("#151515") : Color.parseColor("#F3F3F3");
      int secondaryFg = fgColor;

      int dp4 = dp(4);
      int dp8 = dp(8);
      int dp10 = dp(10);
      int dp12 = dp(12);
      int dp16 = dp(16);
      int dp20 = dp(20);
      int dp24 = dp(24);
      int dp40 = dp(40);
      int dp48 = dp(48);

      LinearLayout root = new LinearLayout(context);
      root.setOrientation(LinearLayout.VERTICAL);
      root.setPadding(dp20, dp10, dp20, dp24);
      GradientDrawable sheetBg = new GradientDrawable();
      sheetBg.setColor(surfaceColor);
      sheetBg.setStroke(dp(1), borderColor);
      sheetBg.setCornerRadii(new float[] {dp24, dp24, dp24, dp24, 0f, 0f, 0f, 0f});
      root.setBackground(sheetBg);

      View handle = new View(context);
      GradientDrawable handleBg = new GradientDrawable();
      handleBg.setColor(handleColor);
      handleBg.setCornerRadius(dp(2));
      handle.setBackground(handleBg);
      LinearLayout.LayoutParams handleParams = new LinearLayout.LayoutParams(dp40, dp4);
      handleParams.gravity = Gravity.CENTER_HORIZONTAL;
      handleParams.bottomMargin = dp16;
      root.addView(handle, handleParams);

      if (!TextUtils.isEmpty(title)) {
        TextView titleView = new TextView(context);
        titleView.setText(title);
        titleView.setTextColor(fgColor);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f);
        titleView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        titleParams.bottomMargin = dp8;
        root.addView(titleView, titleParams);
      }

      TextView messageView = new TextView(context);
      messageView.setTextColor(mutedFgColor);
      messageView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
      messageView.setLineSpacing(0f, 1.35f);
      LinearLayout.LayoutParams messageParams = new LinearLayout.LayoutParams(
          ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
      messageParams.bottomMargin = dp12;
      if (TextUtils.isEmpty(message)) {
        messageView.setVisibility(View.GONE);
      } else {
        messageView.setText(message);
      }
      root.addView(messageView, messageParams);

      if (customView != null) {
        if (customView.getParent() instanceof ViewGroup parent) {
          parent.removeView(customView);
        }
        LinearLayout.LayoutParams contentParams = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        contentParams.bottomMargin = dp16;
        root.addView(customView, contentParams);
      }

      int buttonCount = (positiveLabel != null ? 1 : 0)
          + (negativeLabel != null ? 1 : 0)
          + (neutralLabel != null ? 1 : 0);

      Button negativeBtn = negativeLabel != null
          ? makePillButton(negativeLabel, secondaryBg, secondaryFg, dp48, dp24, dp16)
          : null;
      Button neutralBtn = neutralLabel != null
          ? makePillButton(neutralLabel, secondaryBg, secondaryFg, dp48, dp24, dp16)
          : null;
      Button positiveBtn = positiveLabel != null
          ? makePillButton(positiveLabel, primaryBg, primaryFg, dp48, dp24, dp16)
          : null;

      AlphaBottomSheet sheet = new AlphaBottomSheet(
          context, messageView, positiveBtn, negativeBtn, neutralBtn);
      sheet.requestWindowFeature(Window.FEATURE_NO_TITLE);

      if (buttonCount > 0) {
        LinearLayout actions = new LinearLayout(context);
        boolean stacked = buttonCount >= 3;
        actions.setOrientation(stacked ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams actionsParams = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        actionsParams.topMargin = dp4;

        if (stacked) {
          if (positiveBtn != null) addStacked(actions, positiveBtn, dp10);
          if (neutralBtn != null) addStacked(actions, neutralBtn, dp10);
          if (negativeBtn != null) addStacked(actions, negativeBtn, 0);
        } else {
          if (negativeBtn != null) {
            addRowButton(actions, negativeBtn, positiveBtn != null || neutralBtn != null ? dp10 : 0);
          }
          if (neutralBtn != null) {
            addRowButton(actions, neutralBtn, positiveBtn != null ? dp10 : 0);
          }
          if (positiveBtn != null) {
            addRowButton(actions, positiveBtn, 0);
          }
        }
        root.addView(actions, actionsParams);
      }

      if (positiveBtn != null) {
        positiveBtn.setOnClickListener(view -> {
          if (positiveListener != null) positiveListener.onClick(sheet, DialogInterface.BUTTON_POSITIVE);
          sheet.dismiss();
        });
      }
      if (negativeBtn != null) {
        negativeBtn.setOnClickListener(view -> {
          if (negativeListener != null) negativeListener.onClick(sheet, DialogInterface.BUTTON_NEGATIVE);
          sheet.dismiss();
        });
      }
      if (neutralBtn != null) {
        neutralBtn.setOnClickListener(view -> {
          if (neutralListener != null) neutralListener.onClick(sheet, DialogInterface.BUTTON_NEUTRAL);
          sheet.dismiss();
        });
      }
      if (cancelListener != null) {
        sheet.setOnCancelListener(cancelListener);
      }

      sheet.setContentView(root);
      Window window = sheet.getWindow();
      if (window != null) {
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        window.setGravity(Gravity.BOTTOM);
        window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        window.setDimAmount(night ? 0.60f : 0.45f);
      }
      return sheet;
    }

    private void addStacked(LinearLayout container, Button button, int bottomMargin) {
      LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
          ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
      params.bottomMargin = bottomMargin;
      container.addView(button, params);
    }

    private void addRowButton(LinearLayout container, Button button, int endMargin) {
      LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
          0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
      params.setMarginEnd(endMargin);
      container.addView(button, params);
    }

    private Button makePillButton(
        CharSequence label, int bgColor, int textColor, int minHeight, int radius, int horizPad) {
      Button button = new Button(context);
      button.setText(label);
      button.setAllCaps(false);
      button.setTextColor(textColor);
      button.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
      button.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
      button.setMinimumHeight(minHeight);
      button.setMinHeight(minHeight);
      button.setPadding(horizPad, 0, horizPad, 0);
      GradientDrawable bg = new GradientDrawable();
      bg.setColor(bgColor);
      bg.setCornerRadius(radius);
      button.setBackground(bg);
      return button;
    }

    private int dp(int value) {
      float density = context.getResources().getDisplayMetrics().density;
      return Math.max(1, Math.round(value * density));
    }
  }
}
