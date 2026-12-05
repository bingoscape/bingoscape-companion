package org.bingoscape.services;

import com.google.gson.Gson;
import org.bingoscape.PluginVersion;
import org.bingoscape.models.ApiError;
import org.bingoscape.models.AuthResult;
import org.bingoscape.models.AutoSubmissionMetadata;
import org.bingoscape.models.AutoSubmissionResult;
import org.bingoscape.models.EventData;
import org.junit.Test;

import java.io.IOException;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class BingoScapeApiServiceTest {
    private final FakeHttp server = new FakeHttp();
    private final TestConfig config = new TestConfig();
    private final BingoScapeApiService api = new BingoScapeApiService(server.client(), new Gson(), config);

    private AuthResult verify() throws Exception {
        CompletableFuture<AuthResult> result = new CompletableFuture<>();
        api.verifyKey(result::complete, error -> result.completeExceptionally(new AssertionError("error: " + error)));
        return FakeHttp.await(result);
    }

    private ApiError verifyError() throws Exception {
        CompletableFuture<ApiError> result = new CompletableFuture<>();
        api.verifyKey(ok -> result.completeExceptionally(new AssertionError("expected an error")), result::complete);
        return FakeHttp.await(result);
    }

    private ApiError eventsError() throws Exception {
        CompletableFuture<ApiError> result = new CompletableFuture<>();
        api.fetchEvents(ok -> result.completeExceptionally(new AssertionError("expected an error")), result::complete);
        return FakeHttp.await(result);
    }

    private static void assertFriendly(ApiError error) {
        assertFalse("raw response leaked: " + error.getMessage(), error.getMessage().contains("Response{"));
        assertFalse("raw body leaked: " + error.getMessage(), error.getMessage().contains("<html>"));
    }

    // ------------------------------------------------------------ key verification

    @Test
    public void verifyKeyReturnsWhoTheKeyBelongsTo() throws Exception {
        server.respond(200, "{\"valid\":true,\"user\":{\"name\":\"Zezima\",\"runescapeName\":\"Zezima\"}}");

        AuthResult result = verify();

        assertTrue(result.isValid());
        assertEquals("Zezima", result.getUser().getName());
        assertEquals("Zezima", result.getUser().getRunescapeName());
        assertEquals("/api/runelite/auth", server.lastRequest().url().encodedPath());
        assertEquals("POST", server.lastRequest().method());
    }

    @Test
    public void verifyKeySendsTheTrimmedKey() throws Exception {
        config.apiKey = "  bsn_abc \n";
        server.respond(200, "{\"valid\":true,\"user\":{\"name\":\"A\"}}");

        verify();

        assertEquals("{\"apiKey\":\"bsn_abc\"}", server.lastRequestBody());
    }

    @Test
    public void verifyKeyExplainsARevokedKey() throws Exception {
        server.respond(401, "{\"valid\":false,\"reason\":\"revoked\",\"code\":\"key_revoked\"}");

        ApiError error = verifyError();

        assertEquals(401, error.getStatusCode());
        assertEquals("key_revoked", error.getCode());
        assertTrue(error.isKeyRejected());
        assertTrue(error.getMessage(), error.getMessage().contains("revoked"));
        assertFriendly(error);
    }

    @Test
    public void verifyKeyWithoutAKeySendsNothing() throws Exception {
        config.apiKey = "   ";

        ApiError error = verifyError();

        assertEquals(ApiError.CODE_KEY_MISSING, error.getCode());
        assertTrue(server.requests.isEmpty());
    }

    // ------------------------------------------------------------ headers and server trust

    @Test
    public void everyCallSendsThePluginVersionAndTheTrimmedKey() throws Exception {
        config.apiKey = " bsn_abc ";
        server.respond(200, "[]");
        CompletableFuture<List<EventData>> events = new CompletableFuture<>();

        api.fetchEvents(events::complete, error -> events.completeExceptionally(new AssertionError(error)));
        FakeHttp.await(events);

        assertEquals(PluginVersion.VERSION, server.lastRequest().header(BingoScapeApiService.PLUGIN_VERSION_HEADER));
        assertEquals("Bearer bsn_abc", server.lastRequest().header("Authorization"));
    }

    @Test
    public void aForeignServerNeverReceivesTheKey() throws Exception {
        config.apiBaseUrl = "https://bingoscape.example.com";

        ApiError error = eventsError();

        assertEquals(ApiError.CODE_UNTRUSTED_SERVER, error.getCode());
        assertTrue(error.getMessage(), error.getMessage().contains("bingoscape.example.com"));
        assertTrue(server.requests.isEmpty());
    }

    @Test
    public void theDeveloperOverrideAllowsACustomServer() throws Exception {
        config.apiBaseUrl = "https://dev.example.com";
        config.allowCustomServer = true;
        server.respond(200, "[]");
        CompletableFuture<List<EventData>> events = new CompletableFuture<>();

        api.fetchEvents(events::complete, error -> events.completeExceptionally(new AssertionError(error)));

        assertTrue(FakeHttp.await(events).isEmpty());
        assertEquals("dev.example.com", server.lastRequest().url().host());
    }

    // ------------------------------------------------------------ status handling

    @Test
    public void anExpiredKeyGetsAFriendlyMessage() throws Exception {
        server.respond(401, "{\"error\":\"This API key has expired\",\"code\":\"key_expired\"}");

        ApiError error = eventsError();

        assertEquals("key_expired", error.getCode());
        assertTrue(error.isKeyRejected());
        assertTrue(error.getMessage(), error.getMessage().contains("expired"));
        assertFriendly(error);
    }

    @Test
    public void aReadOnlyKeyIsExplained() throws Exception {
        server.respond(403, "{\"error\":\"nope\",\"code\":\"key_missing_scope\"}");

        ApiError error = eventsError();

        assertEquals("key_missing_scope", error.getCode());
        assertTrue(error.getMessage(), error.getMessage().toLowerCase().contains("read-only"));
    }

    @Test
    public void aForbiddenAnswerShowsTheServersMessage() throws Exception {
        server.respond(403, "{\"error\":\"Not a participant in this event\"}");

        ApiError error = eventsError();

        assertEquals("Not a participant in this event", error.getMessage());
        assertFalse(error.isKeyRejected());
    }

    @Test
    public void rateLimitingSaysWhenToTryAgain() throws Exception {
        server.respond(429, "{\"error\":\"Too many requests\",\"code\":\"RATE_LIMITED\"}").retryAfter("30");

        ApiError error = eventsError();

        assertEquals(429, error.getStatusCode());
        assertEquals(30, error.getRetryAfterSeconds());
        assertTrue(error.getMessage(), error.getMessage().contains("30"));
    }

    @Test
    public void aNetworkFailureIsReportedWithoutStackDetails() throws Exception {
        server.fail(new IOException("connect timed out to 1.2.3.4"));

        ApiError error = eventsError();

        assertEquals(ApiError.NO_RESPONSE, error.getStatusCode());
        assertEquals(ApiError.CODE_NETWORK, error.getCode());
        assertFalse(error.getMessage().contains("1.2.3.4"));
    }

    @Test
    public void aNonJsonServerErrorDoesNotLeakTheBody() throws Exception {
        server.respond(502, "<html>Bad gateway</html>").contentType("text/html");

        ApiError error = eventsError();

        assertEquals(502, error.getStatusCode());
        assertFriendly(error);
    }

    @Test
    public void malformedJsonOnSuccessIsAnError() throws Exception {
        server.respond(200, "{not json");

        ApiError error = eventsError();

        assertEquals(ApiError.CODE_INVALID_RESPONSE, error.getCode());
        assertFriendly(error);
    }

    @Test
    public void anEmptySuccessBodyIsAnError() throws Exception {
        server.respond(200, "");

        ApiError error = eventsError();

        assertEquals(ApiError.CODE_INVALID_RESPONSE, error.getCode());
    }

    // ------------------------------------------------------------ auto-submissions

    @Test
    public void autoSubmissionReportsWhyItWasLeftForReview() throws Exception {
        server.respond(200, "{\"id\":\"" + UUID.randomUUID() + "\",\"title\":\"Board\",\"autoApproved\":false,"
                + "\"autoMatchReason\":\"rsn_mismatch\",\"duplicate\":false}");
        CompletableFuture<AutoSubmissionResult> result = new CompletableFuture<>();

        api.submitTileAutomatic(UUID.randomUUID(), new byte[]{1}, AutoSubmissionMetadata.builder()
                        .itemId(4151).accountName("Me").accountHash("-123").clientEventId("abc").build(),
                result::complete, error -> result.completeExceptionally(new AssertionError(error)));
        AutoSubmissionResult submitted = FakeHttp.await(result);

        assertFalse(submitted.isAutoApproved());
        assertEquals("rsn_mismatch", submitted.getAutoMatchReason());
        assertEquals("Board", submitted.getBingo().getTitle());
        assertTrue(server.lastRequestBody().contains("\"accountHash\":\"-123\""));
        assertTrue(server.lastRequestBody().contains("\"clientEventId\":\"abc\""));
    }

    @Test
    public void autoSubmissionWithoutReviewReasonHasNone() throws Exception {
        server.respond(200, "{\"id\":\"" + UUID.randomUUID() + "\",\"autoApproved\":true}");
        CompletableFuture<AutoSubmissionResult> result = new CompletableFuture<>();

        api.submitTileAutomatic(UUID.randomUUID(), new byte[]{1}, AutoSubmissionMetadata.builder().build(),
                result::complete, error -> result.completeExceptionally(new AssertionError(error)));

        AutoSubmissionResult submitted = FakeHttp.await(result);
        assertTrue(submitted.isAutoApproved());
        assertNull(submitted.getAutoMatchReason());
    }
}
