package org.bingoscape.services;

import com.google.gson.Gson;
import org.bingoscape.models.ApiError;
import org.bingoscape.models.AuthResult;
import org.bingoscape.models.DeviceCode;
import org.bingoscape.models.DeviceCodeRequest;
import org.bingoscape.models.DevicePollResult;
import org.bingoscape.models.EventData;
import org.junit.Test;

import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** Linking the plugin with a code (device flow) and using the rotating tokens it gets. */
public class DeviceLinkApiTest {
    private static final String CODE_PATH = "/api/runelite/v1/device/code";
    private static final String TOKEN_PATH = "/api/runelite/v1/device/token";
    private static final String REFRESH_PATH = "/api/runelite/v1/device/refresh";
    private static final String EVENTS_PATH = "/api/runelite/events";
    private static final String TOKENS = "{\"tokenType\":\"Bearer\",\"accessToken\":\"bsa_new\",\"refreshToken\":\"bsr_new\","
            + "\"expiresIn\":3600,\"user\":{\"name\":\"Zezima\",\"runescapeName\":\"Zezima\"},\"device\":{\"name\":\"RuneLite\"}}";

    private final FakeHttp server = new FakeHttp();
    private final TestConfig config = new TestConfig();
    private final BingoScapeApiService api = new BingoScapeApiService(server.client(), new Gson(), config);

    private DeviceCode requestCode() throws Exception {
        CompletableFuture<DeviceCode> result = new CompletableFuture<>();
        api.requestDeviceCode(new DeviceCodeRequest("RuneLite", "Iron Man", "123"), result::complete,
                error -> result.completeExceptionally(new AssertionError("error: " + error)));
        return FakeHttp.await(result);
    }

    private DevicePollResult poll() throws Exception {
        CompletableFuture<DevicePollResult> result = new CompletableFuture<>();
        api.pollDeviceToken("device-code", result::complete);
        return FakeHttp.await(result);
    }

    private List<EventData> events() throws Exception {
        CompletableFuture<List<EventData>> result = new CompletableFuture<>();
        api.fetchEvents(result::complete, error -> result.completeExceptionally(new AssertionError("error: " + error)));
        return FakeHttp.await(result);
    }

    private ApiError eventsError() throws Exception {
        CompletableFuture<ApiError> result = new CompletableFuture<>();
        api.fetchEvents(ok -> result.completeExceptionally(new AssertionError("expected an error")), result::complete);
        return FakeHttp.await(result);
    }

    private void linked() {
        config.apiKey = "";
        config.accessToken = "bsa_old";
        config.refreshToken = "bsr_old";
    }

    // ------------------------------------------------------------ starting a link

    @Test
    public void requestsACodeWithTheGameAccountAndNoCredential() throws Exception {
        server.respond(200, "{\"deviceCode\":\"dc\",\"userCode\":\"K7Q-4MX\",\"verificationUri\":\"https://bingoscape.org/link\","
                + "\"verificationUriComplete\":\"https://bingoscape.org/link?code=K7Q-4MX\",\"expiresIn\":600,\"interval\":5}");

        DeviceCode code = requestCode();

        assertEquals("K7Q-4MX", code.getUserCode());
        assertEquals("https://bingoscape.org/link?code=K7Q-4MX", code.getVerificationUriComplete());
        assertEquals(5, code.getInterval());
        assertEquals(CODE_PATH, server.lastRequest().url().encodedPath());
        assertNull(server.lastRequest().header("Authorization"));
        String body = server.lastRequestBody();
        assertTrue(body, body.contains("\"rsn\":\"Iron Man\""));
        assertTrue(body, body.contains("\"accountHash\":\"123\""));
    }

    @Test
    public void doesNotStartALinkWithAnUntrustedServer() throws Exception {
        config.apiBaseUrl = "https://bingoscape.evil.example";
        CompletableFuture<ApiError> result = new CompletableFuture<>();

        api.requestDeviceCode(new DeviceCodeRequest("RuneLite", null, null),
                ok -> result.completeExceptionally(new AssertionError("expected an error")), result::complete);

        assertEquals(ApiError.CODE_UNTRUSTED_SERVER, FakeHttp.await(result).getCode());
        assertTrue(server.requests.isEmpty());
    }

    // ------------------------------------------------------------ polling

    @Test
    public void pollingBeforeApprovalIsPending() throws Exception {
        server.respond(400, "{\"error\":\"authorization_pending\"}");

        assertEquals(DevicePollResult.Status.PENDING, poll().getStatus());
        assertEquals(TOKEN_PATH, server.lastRequest().url().encodedPath());
        assertEquals("{\"deviceCode\":\"device-code\"}", server.lastRequestBody());
    }

    @Test
    public void slowDownCarriesTheNewInterval() throws Exception {
        server.respond(400, "{\"error\":\"slow_down\",\"interval\":10}");

        DevicePollResult result = poll();

        assertEquals(DevicePollResult.Status.SLOW_DOWN, result.getStatus());
        assertEquals(10, result.getInterval());
    }

    @Test
    public void expiredDeniedAndUnknownCodesEndTheLink() throws Exception {
        server.respond(400, "{\"error\":\"expired_token\"}");
        assertEquals(DevicePollResult.Status.EXPIRED, poll().getStatus());

        server.respond(400, "{\"error\":\"access_denied\"}");
        assertEquals(DevicePollResult.Status.DENIED, poll().getStatus());

        server.respond(400, "{\"error\":\"invalid_grant\"}");
        assertEquals(DevicePollResult.Status.EXPIRED, poll().getStatus());
    }

    @Test
    public void aNetworkProblemWhilePollingIsAnErrorToRetry() throws Exception {
        server.fail(new java.io.IOException("offline"));

        DevicePollResult result = poll();

        assertEquals(DevicePollResult.Status.ERROR, result.getStatus());
        assertEquals(ApiError.CODE_NETWORK, result.getError().getCode());
    }

    @Test
    public void approvalStoresTheTokensAndReplacesTheLegacyKey() throws Exception {
        config.apiKey = "bsn_legacy";
        server.respond(200, TOKENS);

        DevicePollResult result = poll();

        assertEquals(DevicePollResult.Status.LINKED, result.getStatus());
        assertEquals("Zezima", result.getUser().getName());
        assertEquals("bsa_new", config.accessToken);
        assertEquals("bsr_new", config.refreshToken);
        assertEquals("", config.apiKey);
        assertTrue(api.isLinked());
    }

    // ------------------------------------------------------------ using the tokens

    @Test
    public void linkedRequestsSendTheAccessToken() throws Exception {
        linked();
        server.respond(200, "[]");

        events();

        assertEquals("Bearer bsa_old", server.lastRequest().header("Authorization"));
    }

    @Test
    public void anExpiredAccessTokenIsRefreshedAndTheRequestRetried() throws Exception {
        linked();
        server.enqueue(EVENTS_PATH, 401, "{\"error\":\"expired\",\"code\":\"token_expired\"}");
        server.enqueue(REFRESH_PATH, 200, TOKENS);
        server.respond(200, "[]");

        assertTrue(events().isEmpty());

        assertEquals("{\"refreshToken\":\"bsr_old\"}", server.requestBodies.get(1));
        assertEquals("Bearer bsa_new", server.lastRequest().header("Authorization"));
        assertEquals("bsa_new", config.accessToken);
        assertEquals("bsr_new", config.refreshToken);
    }

    @Test
    public void aRefusedRefreshEndsTheLink() throws Exception {
        linked();
        server.enqueue(EVENTS_PATH, 401, "{\"code\":\"token_expired\"}");
        server.enqueue(REFRESH_PATH, 400, "{\"error\":\"invalid_grant\"}");

        ApiError error = eventsError();

        assertEquals(ApiError.CODE_LINK_ENDED, error.getCode());
        assertTrue(error.isKeyRejected());
        assertTrue(error.getMessage(), error.getMessage().contains("Link account"));
        assertEquals("", config.accessToken);
        assertEquals("", config.refreshToken);
        assertFalse(api.isLinked());
    }

    @Test
    public void aRevokedDeviceEndsTheLink() throws Exception {
        linked();
        server.respond(401, "{\"code\":\"key_revoked\"}");

        ApiError error = eventsError();

        assertEquals(ApiError.CODE_LINK_ENDED, error.getCode());
        assertFalse(api.isLinked());
    }

    @Test
    public void concurrentExpiredRequestsRefreshOnlyOnce() throws Exception {
        linked();
        // Every request with the old access token is told it expired
        server.responder(request -> EVENTS_PATH.equals(request.url().encodedPath())
                && "Bearer bsa_old".equals(request.header("Authorization"))
                ? new Object[]{401, "{\"code\":\"token_expired\"}"} : null);
        server.enqueue(REFRESH_PATH, 200, TOKENS);
        server.enqueue(REFRESH_PATH, 400, "{\"error\":\"invalid_grant\"}");
        server.respond(200, "[]");

        CompletableFuture<List<EventData>> first = new CompletableFuture<>();
        CompletableFuture<List<EventData>> second = new CompletableFuture<>();
        api.fetchEvents(first::complete, e -> first.completeExceptionally(new AssertionError(e.getCode())));
        api.fetchEvents(second::complete, e -> second.completeExceptionally(new AssertionError(e.getCode())));

        FakeHttp.await(first);
        FakeHttp.await(second);
        assertEquals(1, server.countRequests(REFRESH_PATH));
    }

    @Test
    public void verifyingALinkAsksWhoTheDeviceBelongsTo() throws Exception {
        linked();
        server.respond(200, "{\"user\":{\"name\":\"Zezima\",\"runescapeName\":\"Zezima\"},\"credential\":{\"kind\":\"device\"}}");
        CompletableFuture<AuthResult> result = new CompletableFuture<>();

        api.verifyKey(result::complete, e -> result.completeExceptionally(new AssertionError(e.getCode())));

        AuthResult auth = FakeHttp.await(result);
        assertTrue(auth.isValid());
        assertEquals("Zezima", auth.getUser().getName());
        assertEquals("/api/runelite/v1/me", server.lastRequest().url().encodedPath());
        assertEquals("GET", server.lastRequest().method());
    }

    @Test
    public void unlinkForgetsTheTokens() {
        linked();

        api.unlink();

        assertEquals("", config.accessToken);
        assertEquals("", config.refreshToken);
        assertFalse(api.isLinked());
    }

    // ------------------------------------------------------------ unlinking on the server

    private ApiError revoke() throws Exception {
        CompletableFuture<ApiError> result = new CompletableFuture<>();
        api.revokeLink(result::complete);
        return FakeHttp.await(result);
    }

    @Test
    public void unlinkingEndsTheLinkOnTheServerWithTheRefreshToken() throws Exception {
        linked();
        server.respond(200, "{\"revoked\":true}");

        assertNull(revoke());

        assertEquals("/api/runelite/v1/device/revoke", server.lastRequest().url().encodedPath());
        assertEquals("{\"refreshToken\":\"bsr_old\"}", server.lastRequestBody());
        assertNull(server.lastRequest().header("Authorization"));
        assertFalse(api.isLinked());
        assertEquals("", config.accessToken);
    }

    @Test
    public void unlinkingForgetsTheTokensEvenWhenTheServerCannotBeReached() throws Exception {
        linked();
        server.fail(new java.io.IOException("offline"));

        ApiError error = revoke();

        assertEquals(ApiError.CODE_NETWORK, error.getCode());
        assertFalse(api.isLinked());
    }

    @Test
    public void unlinkingWithoutALinkSendsNothing() throws Exception {
        config.refreshToken = "";

        assertNull(revoke());

        assertTrue(server.requests.isEmpty());
    }
}
