// spec/agent/index.md, "In local mode a text turn is answered on the phone or not at all"
package ai.alphacompute.alphaphone;

import ai.eliza.os.agent.AgentChannel;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import org.json.JSONException;
import org.json.JSONObject;

/** Admission for a running resident changing text providers. No draft or credential enters the sync. */
final class AlphaInferenceSync {
  private final Executor serial;
  private final Runnable changed;
  private long revision;
  private long blockedEpoch;
  private long localEpoch;
  private Runnable retry;

  AlphaInferenceSync(Executor serial, Runnable changed) {
    this.serial = serial;
    this.changed = changed;
  }

  // spec/app/assistant/reply.md, "Story: Understand why a reply did not finish"
  synchronized void confirmMode(long epoch, String mode) {
    localEpoch = "local".equals(mode) ? epoch : 0;
  }

  synchronized long localRevision(long epoch) {
    return epoch > 0 && localEpoch == epoch && !pending(epoch) ? revision : -1;
  }

  synchronized void hold(long epoch) {
    revision++;
    blockedEpoch = epoch;
    localEpoch = 0;
    retry = null;
  }

  synchronized boolean pending(long epoch) {
    return epoch > 0 && blockedEpoch == epoch;
  }

  synchronized boolean admit(long epoch) {
    if (!pending(epoch)) return true;
    if (retry != null) {
      Runnable task = retry;
      retry = null;
      serial.execute(task);
    }
    return false;
  }

  void select(long epoch, String mode, String model, BooleanSupplier current,
      Function<byte[], CompletableFuture<AgentChannel.Response>> dispatch) {
    final long ticket;
    synchronized (this) {
      hold(epoch);
      ticket = revision;
    }
    changed.run();
    serial.execute(new Runnable() {
      @Override public void run() {
        for (int attempt = 0; attempt < 2; attempt++) {
          if (!latest(ticket)) return;
          try {
            if (!current.getAsBoolean()) break;
            byte[] request = new JSONObject().put("mode", mode).put("modelId", model)
                .put("modeRevision", ticket).toString().getBytes(StandardCharsets.UTF_8);
            var answer = dispatch.apply(request);
            if (answer == null) break;
            try {
              if (!confirms(answer.get(15, TimeUnit.SECONDS), ticket, mode, model)) continue;
            } finally {
              if (!answer.isDone()) answer.cancel(false);
            }
            if (!current.getAsBoolean()) break;
            synchronized (AlphaInferenceSync.this) {
              if (!latest(ticket)) return;
              confirmMode(epoch, mode);
              blockedEpoch = 0;
              retry = null;
            }
            changed.run();
            return;
          } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            break;
          } catch (ExecutionException | RuntimeException | TimeoutException | JSONException failed) {
            continue;
          }
        }
        synchronized (AlphaInferenceSync.this) {
          if (latest(ticket)) retry = this;
        }
      }
    });
  }

  private synchronized boolean latest(long ticket) {
    return revision == ticket;
  }

  private static boolean confirms(AgentChannel.Response answer, long ticket, String mode, String model)
      throws JSONException {
    if (answer == null || answer.status() != 200 || answer.body() == null) return false;
    JSONObject result = new JSONObject(new String(answer.body(), StandardCharsets.UTF_8));
    Object seen = result.opt("modeRevision");
    return (seen instanceof Integer || seen instanceof Long) && ((Number) seen).longValue() == ticket
        && Boolean.TRUE.equals(result.opt("ok")) && mode.equals(result.opt("mode"))
        && model.equals(result.opt("activeModelId"));
  }
}
