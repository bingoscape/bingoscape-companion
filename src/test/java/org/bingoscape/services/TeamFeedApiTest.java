package org.bingoscape.services;

import com.google.gson.Gson;
import org.bingoscape.models.ApiError;
import org.bingoscape.models.ServerMeta;
import org.bingoscape.models.TeamFeedResponse;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** Server capabilities (/v1/meta), the unified team feed (/v1/feed) and the live stream (/v1/stream). */
public class TeamFeedApiTest {
    private static final String META_PATH = "/api/runelite/v1/meta";
    private static final String FEED_PATH = "/api/runelite/v1/feed";
    private static final String STREAM_PATH = "/api/runelite/v1/stream";
    private static final String REFRESH_PATH = "/api/runelite/v1/device/refresh";

    private final FakeHttp server = new FakeHttp();
    private final TestConfig config = new TestConfig();
    private final BingoScapeApiService api = new BingoScapeApiService(server.client(), new Gson(), config);

    private ServerMeta meta() throws Exception {
        CompletableFuture<ServerMeta> result = new CompletableFuture<>();
        api.fetchMeta(result::complete, error -> result.completeExceptionally(new AssertionError("error: " + error)));
        return FakeHttp.await(result);
    }

    @Test
    public void readsTheAdvertisedFeatures() throws Exception {
        server.respond(200, "{\"apiVersion\":1,\"minPluginVersion\":\"1.0.0\","
                + "\"features\":{\"deviceLink\":true,\"feed\":true,\"stream\":true,\"future\":true}}");

        ServerMeta meta = meta();

        assertTrue(meta.supportsStream());
        assertTrue(meta.supportsFeed());
        assertEquals("1.0.0", meta.getMinPluginVersion());
        assertEquals(META_PATH, server.lastRequest().url().encodedPath());
    }

    @Test
    public void anOlderServerWithoutFeaturesSupportsNeither() throws Exception {
        server.respond(200, "{\"apiVersion\":1}");

        ServerMeta meta = meta();

        assertFalse(meta.supportsStream());
        assertFalse(meta.supportsFeed());
    }

    @Test
    public void pollsTheUnifiedFeedWithItsCursor() throws Exception {
        server.respond(200, "{\"cursor\":\"c2\",\"hasMore\":false,\"resync\":false,\"pollIntervalMs\":5000,"
                + "\"drops\":[{\"id\":\"d1\",\"status\":\"approved\",\"item\":{\"itemId\":4151,\"quantity\":1,\"value\":5}}],"
                + "\"completions\":[{\"id\":\"t1\",\"completedAt\":\"x\",\"bingoId\":\"b\",\"tileTitle\":\"Whip\"}]}");
        CompletableFuture<TeamFeedResponse> result = new CompletableFuture<>();

        api.fetchTeamFeed("c1", 50, result::complete, error -> result.completeExceptionally(new AssertionError("" + error)));
        TeamFeedResponse feed = FakeHttp.await(result);

        assertEquals("c2", feed.getCursor());
        assertEquals("d1", feed.getDrops().get(0).getId());
        assertEquals("Whip", feed.getCompletions().get(0).getTileTitle());
        assertEquals(FEED_PATH, server.lastRequest().url().encodedPath());
        assertEquals("c1", server.lastRequest().url().queryParameter("since"));
        assertEquals("50", server.lastRequest().url().queryParameter("limit"));
    }

    /** Collects what a stream delivers until it closes. */
    private static final class Recorder implements BingoScapeApiService.TeamStreamListener {
        final List<String> events = new ArrayList<>();
        final CompletableFuture<ApiError> closed = new CompletableFuture<>();
        private static final ApiError NONE = new ApiError(0, "none");

        @Override
        public void onEvent(String name, String id, String data) {
            events.add(name + "|" + id + "|" + data);
        }

        @Override
        public void onClosed(ApiError error) {
            closed.complete(error == null ? NONE : error);
        }

        ApiError awaitClosed() throws Exception {
            ApiError error = FakeHttp.await(closed);
            return error == NONE ? null : error;
        }
    }

    @Test
    public void deliversStreamEventsUntilTheServerCloses() throws Exception {
        server.contentType("text/event-stream").respond(200,
                "retry: 5000\n\nid: c1\nevent: ready\ndata: {\"resync\":false}\n\n: heartbeat\n\n"
                        + "event: board\ndata: {\"bingoId\":\"b\"}\n\nevent: bye\ndata: {\"reason\":\"cap\"}\n\n");
        Recorder recorder = new Recorder();

        api.openTeamStream(null, recorder);

        assertNull(recorder.awaitClosed());
        assertEquals(List.of("ready|c1|{\"resync\":false}", "board|null|{\"bingoId\":\"b\"}",
                "bye|null|{\"reason\":\"cap\"}"), recorder.events);
        assertEquals(STREAM_PATH, server.lastRequest().url().encodedPath());
        assertEquals("text/event-stream", server.lastRequest().header("Accept"));
        assertNull(server.lastRequest().header("Last-Event-ID"));
        assertEquals("Bearer bsn_testkey", server.lastRequest().header("Authorization"));
    }

    @Test
    public void resumesFromTheLastEventId() throws Exception {
        server.contentType("text/event-stream").respond(200, "");
        Recorder recorder = new Recorder();

        api.openTeamStream("c9", recorder);
        recorder.awaitClosed();

        assertEquals("c9", server.lastRequest().header("Last-Event-ID"));
    }

    @Test
    public void reportsAnHttpErrorAsTheCloseReason() throws Exception {
        server.retryAfter("30").respond(429, "{\"error\":\"Too many open streams\",\"code\":\"STREAM_LIMIT\"}");
        Recorder recorder = new Recorder();

        api.openTeamStream(null, recorder);
        ApiError error = recorder.awaitClosed();

        assertEquals(429, error.getStatusCode());
        assertEquals(30, error.getRetryAfterSeconds());
        assertTrue(recorder.events.isEmpty());
    }

    @Test
    public void refreshesAnExpiredAccessTokenAndOpensAgain() throws Exception {
        config.apiKey = "";
        config.accessToken = "bsa_old";
        config.refreshToken = "bsr_old";
        server.enqueue(STREAM_PATH, 401, "{\"error\":\"expired\",\"code\":\"token_expired\"}");
        server.enqueue(REFRESH_PATH, 200, "{\"accessToken\":\"bsa_new\",\"refreshToken\":\"bsr_new\"}");
        server.contentType("text/event-stream").respond(200, "id: c1\nevent: ready\ndata: {}\n\n");
        Recorder recorder = new Recorder();

        api.openTeamStream(null, recorder);

        assertNull(recorder.awaitClosed());
        assertEquals(1, recorder.events.size());
        assertEquals("Bearer bsa_new", server.lastRequest().header("Authorization"));
    }

    @Test
    public void cancellingStopsWithoutReportingAnError() throws Exception {
        server.contentType("text/event-stream").respond(200, "id: c1\nevent: ready\ndata: {}\n\n");
        Recorder recorder = new Recorder();

        BingoScapeApiService.StreamHandle handle = api.openTeamStream(null, recorder);
        handle.cancel();

        assertTrue(handle.isCancelled());
    }
}
