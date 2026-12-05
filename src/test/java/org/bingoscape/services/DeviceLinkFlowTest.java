package org.bingoscape.services;

import com.google.gson.Gson;
import org.bingoscape.models.DeviceCode;
import org.bingoscape.models.DeviceCodeRequest;
import org.bingoscape.models.User;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** The plugin side of linking: show the code, poll at the server's pace, stop on the outcome. */
public class DeviceLinkFlowTest {
    private static final String CODE = "{\"deviceCode\":\"dc\",\"userCode\":\"K7Q-4MX\",\"verificationUri\":\"https://bingoscape.org/link\","
            + "\"verificationUriComplete\":\"https://bingoscape.org/link?code=K7Q-4MX\",\"expiresIn\":600,\"interval\":5}";
    private static final String CODE_PATH = "/api/runelite/v1/device/code";
    private static final String TOKEN_PATH = "/api/runelite/v1/device/token";
    private static final String TOKENS = "{\"accessToken\":\"bsa_a\",\"refreshToken\":\"bsr_r\",\"expiresIn\":3600,"
            + "\"user\":{\"name\":\"Zezima\"}}";

    /** Runs scheduled polls only when the test says so, and remembers the delays. */
    private static final class ManualScheduler implements DeviceLinkFlow.Scheduler {
        final List<Runnable> tasks = new ArrayList<>();
        final List<Long> delays = new ArrayList<>();

        @Override
        public synchronized void schedule(Runnable task, long delaySeconds) {
            tasks.add(task);
            delays.add(delaySeconds);
        }

        void runNext() {
            Runnable task;
            synchronized (this) {
                task = tasks.remove(0);
            }
            task.run();
        }

        synchronized long lastDelay() {
            return delays.get(delays.size() - 1);
        }
    }

    /** Records what the panel would be told. */
    private static final class Events implements DeviceLinkFlow.Listener {
        final BlockingQueue<String> events = new LinkedBlockingQueue<>();
        volatile DeviceCode code;
        volatile User user;
        volatile String message;

        @Override
        public void onCode(DeviceCode code) {
            this.code = code;
            events.add("code");
        }

        @Override
        public void onLinked(User user) {
            this.user = user;
            events.add("linked");
        }

        @Override
        public void onEnded(DeviceLinkFlow.Outcome outcome, String message) {
            this.message = message;
            events.add(outcome.name());
        }

        String next() throws InterruptedException {
            String event = events.poll(5, TimeUnit.SECONDS);
            if (event == null) {
                throw new AssertionError("no event");
            }
            return event;
        }
    }

    private final FakeHttp server = new FakeHttp();
    private final TestConfig config = new TestConfig();
    private final BingoScapeApiService api = new BingoScapeApiService(server.client(), new Gson(), config);
    private final ManualScheduler scheduler = new ManualScheduler();
    private final DeviceLinkFlow flow = new DeviceLinkFlow(api, scheduler);
    private final Events events = new Events();

    private void start() throws InterruptedException {
        server.enqueue(CODE_PATH, 200, CODE);
        flow.start(new DeviceCodeRequest("RuneLite", "Zezima", "1"), events);
        assertEquals("code", events.next());
    }

    /** Runs the next scheduled poll and waits until it scheduled the following one (or told the listener). */
    private void pollOnce() throws Exception {
        int scheduledBefore;
        synchronized (scheduler) {
            scheduledBefore = scheduler.tasks.size();
        }
        scheduler.runNext();
        long deadline = System.currentTimeMillis() + 5000;
        while (true) {
            synchronized (scheduler) {
                if (scheduler.tasks.size() == scheduledBefore || !events.events.isEmpty()) {
                    return;
                }
            }
            if (System.currentTimeMillis() > deadline) {
                throw new AssertionError("poll was not handled");
            }
            Thread.sleep(5);
        }
    }

    @Test
    public void showsTheCodeAndPollsAfterTheServersInterval() throws Exception {
        start();

        assertEquals("K7Q-4MX", events.code.getUserCode());
        assertEquals(1, scheduler.tasks.size());
        assertEquals(5, scheduler.lastDelay());
        assertTrue(flow.isRunning());
    }

    @Test
    public void keepsPollingWhilePendingAndStopsWhenLinked() throws Exception {
        start();
        server.enqueue(TOKEN_PATH, 400, "{\"error\":\"authorization_pending\"}");
        server.enqueue(TOKEN_PATH, 200, TOKENS);

        pollOnce();
        assertEquals(1, scheduler.tasks.size());
        assertEquals(5, scheduler.lastDelay());

        scheduler.runNext();
        assertEquals("linked", events.next());
        assertEquals("Zezima", events.user.getName());
        assertTrue(scheduler.tasks.isEmpty());
        assertFalse(flow.isRunning());
        assertEquals("bsa_a", config.accessToken);
    }

    @Test
    public void slowsDownWhenTheServerAsks() throws Exception {
        start();
        server.enqueue(TOKEN_PATH, 400, "{\"error\":\"slow_down\",\"interval\":10}");

        pollOnce();

        assertEquals(10, scheduler.lastDelay());
    }

    @Test
    public void aNetworkHiccupDoesNotStopTheLink() throws Exception {
        start();
        server.enqueue(TOKEN_PATH, 503, "");

        pollOnce();

        assertEquals(1, scheduler.tasks.size());
        assertTrue(flow.isRunning());
    }

    @Test
    public void anExpiredCodeEndsTheLinkWithAHint() throws Exception {
        start();
        server.enqueue(TOKEN_PATH, 400, "{\"error\":\"expired_token\"}");

        scheduler.runNext();

        assertEquals("EXPIRED", events.next());
        assertTrue(events.message, events.message.contains("Link account"));
        assertTrue(scheduler.tasks.isEmpty());
        assertFalse(flow.isRunning());
    }

    @Test
    public void aDeniedLinkEnds() throws Exception {
        start();
        server.enqueue(TOKEN_PATH, 400, "{\"error\":\"access_denied\"}");

        scheduler.runNext();

        assertEquals("DENIED", events.next());
    }

    @Test
    public void cancellingStopsPollingSilently() throws Exception {
        start();

        flow.cancel();
        scheduler.runNext();

        assertFalse(flow.isRunning());
        assertEquals(0, server.countRequests(TOKEN_PATH));
        assertNull(events.events.poll(100, TimeUnit.MILLISECONDS));
    }

    @Test
    public void aCodeRequestThatFailsEndsWithTheReason() throws Exception {
        config.apiBaseUrl = "https://evil.example";

        flow.start(new DeviceCodeRequest("RuneLite", null, null), events);

        assertEquals("FAILED", events.next());
        assertTrue(events.message, events.message.contains("evil.example"));
        assertFalse(flow.isRunning());
    }

    @Test
    public void startingAgainReplacesTheEarlierLink() throws Exception {
        start();
        server.enqueue(CODE_PATH, 200, CODE.replace("K7Q-4MX", "ABC-DEF").replace("\"dc\"", "\"dc2\""));
        flow.start(new DeviceCodeRequest("RuneLite", null, null), events);
        assertEquals("code", events.next());

        scheduler.runNext(); // the first link's poll: ignored
        server.enqueue(TOKEN_PATH, 400, "{\"error\":\"authorization_pending\"}");
        scheduler.runNext();
        Thread.sleep(100);

        assertEquals(1, server.countRequests(TOKEN_PATH));
        assertEquals("{\"deviceCode\":\"dc2\"}", server.lastRequestBody());
    }
}
