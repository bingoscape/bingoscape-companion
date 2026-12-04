package org.bingoscape.services;

import com.google.gson.Gson;
import org.bingoscape.models.TeamCompletionsResponse;
import org.bingoscape.models.TeamDropsResponse;
import org.bingoscape.models.TeamFeedResponse;
import org.junit.After;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * How the team feed is followed: the live stream when the server advertises it, else one unified poll, else
 * the two legacy polls; slower polling while no event is running.
 */
public class TeamFeedModeTest {
    private static final String META = "/api/runelite/v1/meta";
    private static final String STREAM = "/api/runelite/v1/stream";
    private static final String FEED = "/api/runelite/v1/feed";
    private static final String DROPS = "/api/runelite/team-drops";
    private static final String COMPLETIONS = "/api/runelite/team-tile-completions";
    private static final String STREAM_AND_FEED =
            "{\"apiVersion\":1,\"features\":{\"deviceLink\":true,\"feed\":true,\"stream\":true}}";
    private static final String FEED_ONLY = "{\"apiVersion\":1,\"features\":{\"feed\":true,\"stream\":false}}";
    private static final String EMPTY_FEED = "{\"cursor\":\"c1\",\"drops\":[],\"completions\":[],\"pollIntervalMs\":5000}";

    private final FakeHttp server = new FakeHttp();
    private final TestConfig config = new TestConfig();
    private final BingoScapeApiService api = new BingoScapeApiService(server.client(), new Gson(), config);
    private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor();
    private final TeamDropPoller poller = new TeamDropPoller(api, config, executor, null, null, null, null);

    @After
    public void tearDown() {
        poller.stop();
        executor.shutdownNow();
    }

    private void start(boolean activeEvent) {
        poller.configureActivity(() -> activeEvent);
        poller.streamRetryBaseMs = 10;
        poller.start(() -> "Me");
    }

    private static void waitFor(String what, BooleanSupplier condition) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5_000;
        while (!condition.getAsBoolean()) {
            if (System.currentTimeMillis() > deadline) {
                throw new AssertionError("timed out waiting for " + what);
            }
            Thread.sleep(10);
        }
    }

    @Test
    public void followsTheLiveStreamWhenTheServerAdvertisesIt() throws Exception {
        server.enqueue(META, 200, STREAM_AND_FEED);
        server.contentType("text/event-stream").respond(200, "id: c1\nevent: ready\ndata: {\"resync\":false}\n\n");

        start(true);

        waitFor("a stream", () -> server.countRequests(STREAM) >= 1);
        assertEquals(0, server.countRequests(FEED));
        assertEquals(0, server.countRequests(DROPS));
        // The stream ended normally: the next one resumes from the last cursor
        waitFor("a second stream", () -> server.countRequests(STREAM) >= 2);
        assertEquals("c1", server.requestsTo(STREAM).get(1).header("Last-Event-ID"));
    }

    @Test
    public void pollsTheUnifiedFeedWhenThereIsNoStream() throws Exception {
        server.enqueue(META, 200, FEED_ONLY);
        server.respond(200, EMPTY_FEED);

        start(true);

        waitFor("a feed poll", () -> server.countRequests(FEED) >= 1);
        assertEquals(0, server.countRequests(STREAM));
        assertEquals(0, server.countRequests(DROPS));
        assertEquals(0, server.countRequests(COMPLETIONS));
    }

    @Test
    public void pollsTheTwoLegacyFeedsOnAnOlderServer() throws Exception {
        server.enqueue(META, 404, "{\"error\":\"Not found\"}");
        server.respond(200, "{\"cursor\":\"c1\"}");

        start(true);

        waitFor("legacy polls", () -> server.countRequests(DROPS) >= 1 && server.countRequests(COMPLETIONS) >= 1);
        assertEquals(0, server.countRequests(FEED));
    }

    @Test
    public void fallsBackToPollingWhenTheStreamKeepsFailing() throws Exception {
        server.enqueue(META, 200, STREAM_AND_FEED);
        server.responder(request -> request.url().encodedPath().equals(STREAM)
                ? new Object[]{502, "<html>Bad gateway</html>"} : null);
        server.respond(200, EMPTY_FEED);

        start(true);

        waitFor("polling after failed streams", () -> server.countRequests(FEED) >= 1);
        assertEquals(TeamDropPoller.MAX_STREAM_FAILURES, server.countRequests(STREAM));
    }

    @Test
    public void pollsSlowlyInsteadOfStreamingWhileNoEventIsRunning() throws Exception {
        server.enqueue(META, 200, STREAM_AND_FEED);
        server.respond(200, EMPTY_FEED);

        start(false);

        waitFor("a feed poll", () -> server.countRequests(FEED) >= 1);
        Thread.sleep(200);
        assertEquals(0, server.countRequests(STREAM));
        assertEquals(1, server.countRequests(FEED));
    }

    @Test
    public void idlePollingWaitsAtLeastAMinute() {
        assertEquals(TeamDropPoller.IDLE_INTERVAL_MS, TeamDropPoller.pollDelayMs(5_000, false));
        assertEquals(5_000, TeamDropPoller.pollDelayMs(5_000, true));
        assertTrue(TeamDropPoller.IDLE_INTERVAL_MS >= 60_000);
    }

    @Test
    public void reloadsTheShownBoardWhenTheStreamSaysItChanged() throws Exception {
        server.enqueue(META, 200, STREAM_AND_FEED);
        server.contentType("text/event-stream").respond(200,
                "id: c1\nevent: ready\ndata: {\"resync\":false}\n\nevent: board\ndata: {\"bingoId\":\"other\"}\n\n"
                        + "event: board\ndata: {\"bingoId\":\"shown\"}\n\n");
        AtomicInteger refreshes = new AtomicInteger();
        poller.configureBoardRefresh(() -> "shown", refreshes::incrementAndGet);

        start(true);

        waitFor("a board refresh", () -> refreshes.get() >= 1);
        Thread.sleep(50);
        assertTrue(refreshes.get() >= 1);
    }

    // ---- applying feed batches (no I/O)

    private static TeamDropsResponse.Drop drop(String id, String player) {
        TeamDropsResponse.Drop drop = new TeamDropsResponse.Drop();
        drop.setId(id);
        drop.setStatus("approved");
        TeamDropsResponse.Player p = new TeamDropsResponse.Player();
        p.setRunescapeName(player);
        drop.setPlayer(p);
        TeamDropsResponse.Item item = new TeamDropsResponse.Item();
        item.setItemId(4151);
        item.setValue(100);
        drop.setItem(item);
        return drop;
    }

    private static TeamCompletionsResponse.Completion completion(String id, String bingoId) {
        TeamCompletionsResponse.Completion c = new TeamCompletionsResponse.Completion();
        c.setId(id);
        c.setCompletedAt("t");
        c.setBingoId(bingoId);
        return c;
    }

    private static TeamFeedResponse feed(String cursor, List<TeamDropsResponse.Drop> drops,
                                         List<TeamCompletionsResponse.Completion> completions) {
        TeamFeedResponse r = new TeamFeedResponse();
        r.setCursor(cursor);
        r.setDrops(new ArrayList<>(drops));
        r.setCompletions(new ArrayList<>(completions));
        return r;
    }

    @Test
    public void aFeedBatchShowsTeammatesDropsAndCompletionsOnce() {
        TeamDropPoller pure = new TeamDropPoller(null, null, null, null, null, null, null);
        TeamFeedResponse batch = feed("c2", List.of(drop("a", "Mate"), drop("own", "Me")), List.of(completion("t1", "b")));

        TeamDropPoller.FeedBatch first = pure.applyFeed(true, batch, "Me", 0, "b", null);

        assertEquals(1, first.drops.size());
        assertEquals("a", first.drops.get(0).getId());
        assertEquals(1, first.completions.shown.size());
        assertTrue(first.completions.refreshBoard);
        assertEquals("c2", pure.getFeedCursor());

        TeamDropPoller.FeedBatch again = pure.applyFeed(true, batch, "Me", 0, "b", null);
        assertTrue(again.drops.isEmpty());
        assertTrue(again.completions.shown.isEmpty());
    }

    @Test
    public void aBaselineFeedOnlyTakesTheCursor() {
        TeamDropPoller pure = new TeamDropPoller(null, null, null, null, null, null, null);

        TeamDropPoller.FeedBatch batch = pure.applyFeed(false, feed("c1", List.of(drop("a", "Mate")), List.of()), "Me", 0, null, null);

        assertTrue(batch.drops.isEmpty());
        assertEquals("c1", pure.getFeedCursor());
    }

    @Test
    public void aResyncForgetsTheFeedCursor() {
        TeamDropPoller pure = new TeamDropPoller(null, null, null, null, null, null, null);
        pure.applyFeed(true, feed("c1", List.of(), List.of()), "Me", 0, null, null);
        TeamFeedResponse resync = feed("c9", List.of(drop("a", "Mate")), List.of());
        resync.setResync(true);

        assertTrue(pure.applyFeed(true, resync, "Me", 0, null, null).drops.isEmpty());
        assertEquals("c9", pure.getFeedCursor());
    }
}
