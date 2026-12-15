// spec/app/account/records.md, "Story: Restart after a failure that kept records"; spec/app/account/records.md, "Story: Reopen Alpha during a review"
package ai.alphacompute.alphaphone;

import ai.eliza.os.agent.AgentService;
import android.content.Context;
import android.content.SharedPreferences;
import android.provider.Settings;
import java.util.function.BooleanSupplier;
import org.json.JSONException;
import org.json.JSONObject;

/** One foreground owner, one failure, one displayed reading. Neither the count nor the token goes to Settings. */
public final class AlphaRecordsRecovery {
  record Failure(AlphaAgentCredentials.PreferenceVisit owner, long epoch) {}
  enum Result { REFUSED, RECHECK, UNKNOWN, ARCHIVED, START_REQUESTED }

  interface Phone {
    boolean current(Failure failure);
    AgentService.Review read();
    boolean mark(Failure failure);
    int archive(String token);
    boolean settle(Failure failure);
    boolean restart(Failure failure);
  }

  private final Failure failure;
  private final Phone phone;
  private AgentService.Review reading;

  AlphaRecordsRecovery(Failure failure, Phone phone) {
    this.failure = failure;
    this.phone = phone;
  }

  synchronized int read() {
    reading = null;
    if (failure == null || !phone.current(failure)) return 0;
    var review = phone.read();
    if (review == null || review.retainedCount() <= 0 || review.token() == null
        || !review.token().startsWith(failure.epoch() + ".") || review.token().endsWith(".")
        || !phone.current(failure)) return 0;
    reading = review;
    return review.retainedCount();
  }

  synchronized Result approve() {
    var review = reading;
    reading = null;
    if (review == null || !phone.current(failure) || !phone.mark(failure)) return Result.REFUSED;
    if (!phone.current(failure)) return phone.settle(failure) ? Result.REFUSED : Result.UNKNOWN;
    int count = phone.archive(review.token());
    if (count < 0 || count > review.retainedCount()) return Result.UNKNOWN;
    if (count < review.retainedCount()) {
      if (!phone.current(failure) || !phone.settle(failure)) return Result.UNKNOWN;
      return count == 0 ? Result.REFUSED : Result.RECHECK;
    }
    if (!phone.settle(failure)) return Result.UNKNOWN;
    return phone.restart(failure) ? Result.START_REQUESTED : Result.ARCHIVED;
  }

  // The SDK keeps one live token. The app owns its restart and uncertainty
  // journal, but a token can be spent only on the visit that read it.
  private static final Bridge bridge = new Bridge();

  public static JSONObject reviewForApp(Context context) {
    var app = context.getApplicationContext();
    return bridge.review(AlphaAgentService.failedLaunch(app), phone(app, () -> !pending(app)));
  }

  public static JSONObject archiveForApp(String token) {
    return bridge.archive(token);
  }

  static final class Bridge {
    private AlphaRecordsRecovery shown;

    synchronized JSONObject review(Failure failure, Phone phone) {
      var next = new AlphaRecordsRecovery(failure, phone);
      shown = null;
      int count = next.read();
      try {
        if (count <= 0) return new JSONObject().put("kind", "unavailable");
        shown = next;
        return new JSONObject().put("kind", "reviewable").put("reviewToken", next.reading.token())
            .put("retainedCount", count);
      } catch (JSONException impossible) {
        throw new IllegalStateException(impossible);
      }
    }

    synchronized JSONObject archive(String token) {
      var last = shown;
      try {
        if (last == null || !last.reading.token().equals(token)) return new JSONObject().put("kind", "unavailable");
        shown = null;
        int count = last.phone.current(last.failure) ? last.phone.archive(token) : -1;
        if (count < 0 || count > last.reading.retainedCount()) return new JSONObject().put("kind", "unavailable");
        return new JSONObject().put("kind", "archived").put("archivedCount", count);
      } catch (JSONException impossible) {
        throw new IllegalStateException(impossible);
      }
    }
  }

  private static SharedPreferences attempts(Context context) {
    return context.getSharedPreferences("alpha_pending_archives", Context.MODE_PRIVATE);
  }

  private static int boot(Context context) {
    return Settings.Global.getInt(context.getContentResolver(), Settings.Global.BOOT_COUNT, -1);
  }

  static boolean pending(Context context) {
    try {
      var prefs = attempts(context);
      if (prefs.getAll().isEmpty()) return false;
      var owner = AlphaAgentCredentials.owner(context);
      if (owner == null) return true;
      return pending(context, owner.scope());
    } catch (RuntimeException unavailable) {
      return true;
    }
  }

  static synchronized boolean pending(Context context, String scope) {
    var prefs = attempts(context);
    int recorded = prefs.getInt(scope, -1);
    if (recorded < 0) return false;
    int now = boot(context);
    if (now < 0 || recorded == now) return true;
    prefs.edit().remove(scope).apply();
    return false;
  }

  private static synchronized boolean reserve(Context context, String scope) {
    int now = boot(context);
    return now >= 0 && !pending(context, scope) && attempts(context).edit().putInt(scope, now).commit();
  }

  static Phone phone(Context context, BooleanSupplier visible) {
    return new Phone() {
      public boolean current(Failure failure) {
        return visible.getAsBoolean() && AlphaAgentService.stillFailed(context, failure) && visible.getAsBoolean();
      }
      public AgentService.Review read() {
        return AgentService.reviewRecovery(context);
      }
      public boolean mark(Failure failure) {
        return reserve(context, failure.owner().scope());
      }
      public int archive(String token) {
        return AgentService.archiveRecovery(context, token);
      }
      public boolean settle(Failure failure) {
        return attempts(context).edit().remove(failure.owner().scope()).commit();
      }
      public boolean restart(Failure failure) {
        return visible.getAsBoolean() && AlphaAgentService.restartArchived(context, failure);
      }
    };
  }
}
