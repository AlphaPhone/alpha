// spec/app/account/records.md, "Story: Restart after a failure that kept records"
package ai.alphacompute.alphaphone;

import ai.alphacompute.ipc.AlphaIpcContract;
import android.app.Activity;
import android.os.Bundle;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.TextView;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;

/** The SDK can issue an archive token only while its own process is in front. */
public final class AlphaRecordsActivity extends Activity {
  private final ExecutorService worker = Executors.newSingleThreadExecutor();
  private volatile boolean visible;
  private boolean resumed;
  private boolean opened;
  private TextView message;
  private Button confirm;
  private AlphaRecordsRecovery recovery;

  @Override protected void onCreate(Bundle state) {
    super.onCreate(state);
    String caller = getCallingPackage();
    if (state != null || !AlphaHeadlessViewOpenHandler.OS_SETTINGS_PACKAGE.equals(caller)
        || !AlphaIpcContract.hasCoreSignature(this, caller)) {
      finish();
      return;
    }
    getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
    setFinishOnTouchOutside(false);
    setContentView(R.layout.alpha_records);
    message = findViewById(R.id.alpha_records_message);
    confirm = findViewById(R.id.alpha_records_confirm);
    confirm.setOnClickListener(view -> approve());
    findViewById(R.id.alpha_records_close).setOnClickListener(view -> finish());
  }

  @Override protected void onPostResume() {
    super.onPostResume();
    resumed = true;
    if (hasWindowFocus()) open();
  }

  @Override public void onWindowFocusChanged(boolean focused) {
    super.onWindowFocusChanged(focused);
    if (focused) open();
    else if (opened) finish();
  }

  @Override public void finish() {
    visible = false;
    super.finish();
  }

  @Override protected void onPause() {
    resumed = false;
    visible = false;
    super.onPause();
    if (!isFinishing()) finish();
  }

  @Override protected void onDestroy() {
    worker.shutdown();
    super.onDestroy();
  }

  private void open() {
    if (opened || !resumed || isFinishing() || isDestroyed()) return;
    opened = true;
    visible = true;
    String ticket = getIntent().getStringExtra(AlphaIpcContract.EXTRA_RECORDS_TICKET);
    worker.execute(() -> {
      var app = getApplicationContext();
      recovery = new AlphaRecordsRecovery(AlphaAgentService.takeSettingsFailure(app, ticket),
          AlphaRecordsRecovery.phone(app, () -> visible));
      read();
    });
  }

  private void read() {
    int count;
    try {
      count = recovery.read();
    } catch (RuntimeException unavailable) {
      count = 0;
    }
    int kept = count;
    runOnUiThread(() -> {
      if (!visible) return;
      if (kept <= 0) {
        message.setText(R.string.alpha_records_failed);
        return;
      }
      message.setText(getResources().getQuantityString(R.plurals.alpha_records_kept, kept, kept));
      confirm.setVisibility(View.VISIBLE);
    });
  }

  private void approve() {
    if (!visible || !hasWindowFocus() || confirm.getVisibility() != View.VISIBLE) return;
    confirm.setVisibility(View.GONE);
    message.setText(R.string.alpha_records_archiving);
    worker.execute(() -> {
      AlphaRecordsRecovery.Result result;
      try {
        result = recovery.approve();
      } catch (RuntimeException unavailable) {
        result = AlphaRecordsRecovery.Result.UNKNOWN;
      }
      if (result == AlphaRecordsRecovery.Result.RECHECK) {
        read();
        return;
      }
      int words = switch (result) {
        case UNKNOWN -> R.string.alpha_records_unknown;
        case ARCHIVED -> R.string.alpha_records_archived;
        case START_REQUESTED -> R.string.alpha_records_requested;
        default -> R.string.alpha_records_failed;
      };
      runOnUiThread(() -> { if (visible) message.setText(words); });
    });
  }
}
