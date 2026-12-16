package ai.alphacompute.runtime;

import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

final class SuiteScreenResult {
    private static final long READBACK_INTERVAL_MS = 40;
    private static final long CALLBACK_RECOVERY_MS = 160;

    record Schedule(LongSupplier now, BiConsumer<Runnable, Long> postAt, Consumer<Runnable> remove) {}

    private final String readback;
    private final long expires;
    private final Schedule schedule;
    private final BooleanSupplier current;
    private final BiConsumer<String, Consumer<String>> evaluate;
    private final Consumer<String> complete;
    private final Runnable poll = this::poll;
    private boolean finished;

    private SuiteScreenResult(String readback, long expires, Schedule schedule, BooleanSupplier current,
        BiConsumer<String, Consumer<String>> evaluate, Consumer<String> complete) {
        this.readback = readback;
        this.expires = expires;
        this.schedule = schedule;
        this.current = current;
        this.evaluate = evaluate;
        this.complete = complete;
    }

    static void waitFor(String dispatch, String readback, long expires, Schedule schedule, BooleanSupplier current,
        BiConsumer<String, Consumer<String>> evaluate, Consumer<String> complete) {
        new SuiteScreenResult(readback, expires, schedule, current, evaluate, complete).send(dispatch);
    }

    private void poll() {
        send(readback);
    }

    private void send(String script) {
        if (!waiting()) return;
        arm(CALLBACK_RECOVERY_MS);
        evaluate.accept(script, this::receive);
    }

    private void receive(String result) {
        if (!waiting()) return;
        if ("\"applied\"".equals(result)) finish("applied");
        else if ("\"refused\"".equals(result)) finish("refused");
        else if ("\"pending\"".equals(result)) arm(READBACK_INTERVAL_MS);
    }

    private boolean waiting() {
        if (finished) return false;
        if (current.getAsBoolean() && schedule.now().getAsLong() < expires) return true;
        finish("uncertain");
        return false;
    }

    private void arm(long delay) {
        schedule.remove().accept(poll);
        schedule.postAt().accept(poll, Math.min(expires, schedule.now().getAsLong() + delay));
    }

    private void finish(String result) {
        finished = true;
        schedule.remove().accept(poll);
        complete.accept(result);
    }
}
