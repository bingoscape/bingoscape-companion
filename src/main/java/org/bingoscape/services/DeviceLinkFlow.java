package org.bingoscape.services;

import lombok.extern.slf4j.Slf4j;
import org.bingoscape.models.DeviceCode;
import org.bingoscape.models.DeviceCodeRequest;
import org.bingoscape.models.DevicePollResult;
import org.bingoscape.models.User;

import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Links the plugin to a BingoScape account with a code (device flow): asks the server for a code, tells the
 * listener to show it, then polls every {@code interval} seconds (longer after slow_down) until the player
 * approved or denied it on the website, or it expired. Only one link runs at a time; starting again or
 * {@link #cancel()} silently drops the earlier one.
 */
@Slf4j
public class DeviceLinkFlow {
    /** Runs a task after a delay; the plugin's executor in production. */
    public interface Scheduler {
        void schedule(Runnable task, long delaySeconds);

        static Scheduler of(ScheduledExecutorService executor) {
            return (task, delaySeconds) -> executor.schedule(task, delaySeconds, TimeUnit.SECONDS);
        }
    }

    public enum Outcome {
        /** The code expired before it was approved. */
        EXPIRED,
        /** The player denied the link on the website. */
        DENIED,
        /** No code could be requested (server not trusted, unreachable, ...). */
        FAILED
    }

    /** Told about the link's progress; called from HTTP threads. */
    public interface Listener {
        void onCode(DeviceCode code);

        void onLinked(User user);

        void onEnded(Outcome outcome, String message);
    }

    private static final int MIN_INTERVAL_SECONDS = 1;
    private static final int DEFAULT_INTERVAL_SECONDS = 5;

    private final BingoScapeApiService api;
    private final Scheduler scheduler;
    // Bumped by start() and cancel(); answers and polls of an older link are ignored
    private final AtomicInteger generation = new AtomicInteger();
    private volatile boolean running;

    public DeviceLinkFlow(BingoScapeApiService api, Scheduler scheduler) {
        this.api = api;
        this.scheduler = scheduler;
    }

    public boolean isRunning() {
        return running;
    }

    /** Starts linking, replacing a link in progress. */
    public void start(DeviceCodeRequest request, Listener listener) {
        int current = generation.incrementAndGet();
        running = true;
        api.requestDeviceCode(request, code -> {
            if (current != generation.get()) {
                return;
            }
            schedulePoll(current, code.getDeviceCode(), intervalOf(code.getInterval()), listener);
            listener.onCode(code);
        }, error -> {
            if (current != generation.get()) {
                return;
            }
            running = false;
            listener.onEnded(Outcome.FAILED, error.getMessage());
        });
    }

    /** Stops waiting for the link; the listener hears nothing more. */
    public void cancel() {
        generation.incrementAndGet();
        running = false;
    }

    private void schedulePoll(int current, String deviceCode, int interval, Listener listener) {
        scheduler.schedule(() -> poll(current, deviceCode, interval, listener), interval);
    }

    private void poll(int current, String deviceCode, int interval, Listener listener) {
        if (current != generation.get()) {
            return;
        }
        api.pollDeviceToken(deviceCode, result -> {
            if (current != generation.get()) {
                return;
            }
            switch (result.getStatus()) {
                case PENDING:
                    schedulePoll(current, deviceCode, interval, listener);
                    break;
                case SLOW_DOWN:
                    schedulePoll(current, deviceCode, Math.max(interval + DEFAULT_INTERVAL_SECONDS,
                            intervalOf(result.getInterval())), listener);
                    break;
                case ERROR:
                    log.debug("Polling the BingoScape link failed ({}); trying again", result.getError().getCode());
                    schedulePoll(current, deviceCode, interval, listener);
                    break;
                case LINKED:
                    end(current);
                    listener.onLinked(result.getUser());
                    break;
                case DENIED:
                    end(current);
                    listener.onEnded(Outcome.DENIED,
                            "The link was denied on bingoscape.org. Press 'Link account' to try again.");
                    break;
                case EXPIRED:
                default:
                    end(current);
                    listener.onEnded(Outcome.EXPIRED,
                            "The code expired before it was approved. Press 'Link account' for a new code.");
                    break;
            }
        });
    }

    private void end(int current) {
        if (generation.compareAndSet(current, current + 1)) {
            running = false;
        }
    }

    private static int intervalOf(int seconds) {
        return seconds < MIN_INTERVAL_SECONDS ? DEFAULT_INTERVAL_SECONDS : seconds;
    }
}
