package org.bingoscape.services;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import lombok.extern.slf4j.Slf4j;
import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.MultipartBody;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.bingoscape.BingoScapeConfig;
import org.bingoscape.PluginVersion;
import org.bingoscape.models.ApiError;
import org.bingoscape.models.AuthResult;
import org.bingoscape.models.AutoSubmissionMetadata;
import org.bingoscape.models.AutoSubmissionResult;
import org.bingoscape.models.Bingo;
import org.bingoscape.models.DeviceCode;
import org.bingoscape.models.DeviceCodeRequest;
import org.bingoscape.models.DevicePollResult;
import org.bingoscape.models.DeviceTokenResponse;
import org.bingoscape.models.EventData;
import org.bingoscape.models.MeResponse;
import org.bingoscape.models.ServerMeta;
import org.bingoscape.models.TeamFeedResponse;
import org.bingoscape.models.TeamCompletionsResponse;
import org.bingoscape.models.TeamDropsResponse;

import javax.inject.Inject;
import javax.inject.Singleton;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Talks to the BingoScape RuneLite API. Every call goes through {@link #send}: it only sends the credential
 * to a trusted server ({@link ServerTrust}), adds it and the plugin version header, and turns every failure
 * (network, HTTP status, unreadable body) into an {@link ApiError} with a message for the player.
 * <p>
 * The credential is the access token of a linked account ({@link #pollDeviceToken}) or else the legacy API
 * key. An expired access token is refreshed once (one refresh at a time) and the request retried.
 */
@Slf4j
@Singleton
public class BingoScapeApiService {
    /** Header carrying the plugin version; the server records it on the key. */
    public static final String PLUGIN_VERSION_HEADER = "X-BingoScape-Plugin";

    private static final MediaType MEDIA_TYPE_PNG = MediaType.parse("image/png");
    private static final MediaType MEDIA_TYPE_JSON = MediaType.parse("application/json");
    private static final int HTTP_NOT_MODIFIED = 304;

    private final OkHttpClient httpClient;
    private final Gson gson;
    private final BingoScapeConfig config;
    private final BoardEtags boardEtags = new BoardEtags();

    static final String DEVICE_CODE_PATH = "/api/runelite/v1/device/code";
    static final String DEVICE_TOKEN_PATH = "/api/runelite/v1/device/token";
    static final String DEVICE_REFRESH_PATH = "/api/runelite/v1/device/refresh";
    static final String ME_PATH = "/api/runelite/v1/me";
    static final String META_PATH = "/api/runelite/v1/meta";
    static final String REVOKE_PATH = "/api/runelite/v1/device/revoke";
    static final String FEED_PATH = "/api/runelite/v1/feed";
    static final String STREAM_PATH = "/api/runelite/v1/stream";
    /** The server sends a heartbeat every 15 seconds; silence for longer than this means the stream is dead. */
    static final long STREAM_READ_TIMEOUT_SECONDS = 45;
    private volatile OkHttpClient streamClient;

    // Single-flight refresh: requests that find the access token expired wait for one refresh
    private final Object refreshLock = new Object();
    private boolean refreshing;
    private final List<RefreshWaiter> refreshWaiters = new ArrayList<>();

    @Inject
    public BingoScapeApiService(OkHttpClient httpClient, Gson gson, BingoScapeConfig config) {
        this.httpClient = httpClient;
        this.gson = gson;
        this.config = config;
    }

    // ---------------------------------------------------------------- calls

    /**
     * Asks the server who the configured key belongs to ({@code POST /api/runelite/auth}). A refused key
     * calls {@code onError} with the reason as code (key_unknown, key_revoked, key_expired).
     */
    public void verifyKey(Consumer<AuthResult> onSuccess, Consumer<ApiError> onError) {
        if (isLinked()) {
            send(ME_PATH, new Request.Builder(), "me", json -> {
                MeResponse me = gson.fromJson(json, MeResponse.class);
                if (me == null || me.getUser() == null) {
                    return null;
                }
                AuthResult result = new AuthResult();
                result.setValid(true);
                result.setUser(me.getUser());
                return result;
            }, onSuccess, onError);
            return;
        }
        JsonObject body = new JsonObject();
        body.addProperty("apiKey", apiKey());
        Request.Builder request = new Request.Builder()
                .post(RequestBody.create(MEDIA_TYPE_JSON, gson.toJson(body)));
        send("/api/runelite/auth", request, "verify key", json -> {
            AuthResult result = gson.fromJson(json, AuthResult.class);
            if (result != null && !result.isValid()) {
                throw new KeyRejected(result.getReason());
            }
            return result;
        }, onSuccess, onError);
    }

    public void fetchActiveEvents(Consumer<List<EventData>> onSuccess, Consumer<ApiError> onError) {
        fetchEvents(onSuccess, onError);
    }

    public void fetchEvents(Consumer<List<EventData>> onSuccess, Consumer<ApiError> onError) {
        send("/api/runelite/events", new Request.Builder(), "events",
                json -> {
                    EventData[] events = gson.fromJson(json, EventData[].class);
                    return events == null ? null : Arrays.asList(events);
                }, onSuccess, onError);
    }

    /**
     * Polls the team drop feed. A null cursor asks for the head cursor only (no backfill).
     * Errors carry the HTTP status and the Retry-After header (429).
     */
    public void fetchTeamDrops(String cursor, int limit, Consumer<TeamDropsResponse> onSuccess, Consumer<ApiError> onError) {
        fetchFeed("/api/runelite/team-drops", "team drops", cursor, limit, TeamDropsResponse.class, onSuccess, onError);
    }

    /**
     * Polls the team tile completion feed, same contract as {@link #fetchTeamDrops}.
     */
    public void fetchTeamCompletions(String cursor, int limit, Consumer<TeamCompletionsResponse> onSuccess, Consumer<ApiError> onError) {
        fetchFeed("/api/runelite/team-tile-completions", "team completions", cursor, limit, TeamCompletionsResponse.class, onSuccess, onError);
    }

    private <T> void fetchFeed(String path, String label, String cursor, int limit, Class<T> type,
                               Consumer<T> onSuccess, Consumer<ApiError> onError) {
        send(path, url -> {
            url.addQueryParameter("limit", String.valueOf(limit));
            if (cursor != null) {
                url.addQueryParameter("since", cursor);
            }
        }, new Request.Builder(), label, json -> gson.fromJson(json, type), onSuccess, onError, response -> false);
    }

    /** What the server supports ({@code GET /api/runelite/v1/meta}). */
    public void fetchMeta(Consumer<ServerMeta> onSuccess, Consumer<ApiError> onError) {
        send(META_PATH, new Request.Builder(), "meta", json -> gson.fromJson(json, ServerMeta.class), onSuccess, onError);
    }

    /**
     * Polls the unified team feed (teammates' drops and team completions in one request), same cursor
     * contract as {@link #fetchTeamDrops}. Only on servers whose meta advertises {@code feed}.
     */
    public void fetchTeamFeed(String cursor, int limit, Consumer<TeamFeedResponse> onSuccess, Consumer<ApiError> onError) {
        fetchFeed(FEED_PATH, "team feed", cursor, limit, TeamFeedResponse.class, onSuccess, onError);
    }

    /** Reads the JSON data of a stream event; null when it is not readable. */
    public <T> T readJson(String json, Class<T> type) {
        return parseQuietly(json, type);
    }

    /** Receives the events of the live team stream. Called on an OkHttp thread. */
    public interface TeamStreamListener {
        void onEvent(String name, String id, String data);

        /** The stream ended: null when the server closed it normally, else why it failed. Called once. */
        void onClosed(ApiError error);
    }

    /** An open (or opening) stream; {@link #cancel} closes it without calling {@code onClosed}. */
    public static final class StreamHandle {
        private volatile Call call;
        private volatile boolean cancelled;

        public void cancel() {
            cancelled = true;
            Call current = call;
            if (current != null) {
                current.cancel();
            }
        }

        public boolean isCancelled() {
            return cancelled;
        }

        void attach(Call next) {
            call = next;
            if (cancelled) {
                next.cancel();
            }
        }
    }

    /**
     * Opens the live team feed ({@code GET /api/runelite/v1/stream}, Server-Sent Events). Events go to the
     * listener as they arrive; {@code lastEventId} (the id of the last ready/feed event) resumes without
     * gaps. An expired access token is refreshed once and the stream opened again.
     */
    public StreamHandle openTeamStream(String lastEventId, TeamStreamListener listener) {
        StreamHandle handle = new StreamHandle();
        String credential = credential();
        if (credential.isEmpty()) {
            listener.onClosed(ApiResponses.keyMissing());
            return handle;
        }
        HttpUrl url = trustedUrl(STREAM_PATH, listener::onClosed);
        if (url == null) {
            return handle;
        }
        openStream(url, lastEventId, credential, listener, handle, true);
        return handle;
    }

    private OkHttpClient streamClient() {
        OkHttpClient client = streamClient;
        if (client == null) {
            client = httpClient.newBuilder().readTimeout(STREAM_READ_TIMEOUT_SECONDS, TimeUnit.SECONDS).build();
            streamClient = client;
        }
        return client;
    }

    private void openStream(HttpUrl url, String lastEventId, String credential, TeamStreamListener listener,
                            StreamHandle handle, boolean mayRefresh) {
        if (handle.isCancelled()) {
            return;
        }
        boolean deviceToken = credential.startsWith(ApiKeys.ACCESS_TOKEN_PREFIX);
        Request.Builder request = new Request.Builder().url(url)
                .header("Accept", "text/event-stream")
                .header("Authorization", "Bearer " + credential)
                .header(PLUGIN_VERSION_HEADER, PluginVersion.VERSION);
        if (lastEventId != null) {
            request.header("Last-Event-ID", lastEventId);
        }
        Call call = streamClient().newCall(request.build());
        handle.attach(call);
        call.enqueue(new Callback() {
            @Override
            public void onFailure(Call failed, IOException e) {
                if (!handle.isCancelled()) {
                    log.debug("BingoScape stream failed: {}", e.toString());
                    listener.onClosed(ApiResponses.networkFailure(e));
                }
            }

            @Override
            public void onResponse(Call answered, Response response) {
                try (ResponseBody body = response.body()) {
                    if (!response.isSuccessful()) {
                        String text = body == null ? null : body.string();
                        ApiError error = ApiResponses.fromHttp(response.code(), text, response.header("Retry-After"), gson);
                        if (deviceToken && response.code() == 401) {
                            handleRejectedToken(credential, error, mayRefresh,
                                    fresh -> openStream(url, lastEventId, fresh, listener, handle, false),
                                    listener::onClosed);
                            return;
                        }
                        log.debug("BingoScape stream answered HTTP {} ({})", response.code(), error.getCode());
                        listener.onClosed(error);
                        return;
                    }
                    if (body == null) {
                        listener.onClosed(null);
                        return;
                    }
                    SseParser parser = new SseParser(event -> listener.onEvent(event.getName(), event.getId(), event.getData()));
                    String line;
                    while (!handle.isCancelled() && (line = body.source().readUtf8Line()) != null) {
                        parser.line(line);
                    }
                    parser.line("");
                    if (!handle.isCancelled()) {
                        listener.onClosed(null);
                    }
                } catch (IOException e) {
                    if (!handle.isCancelled()) {
                        log.debug("BingoScape stream ended: {}", e.toString());
                        listener.onClosed(ApiResponses.networkFailure(e));
                    }
                } catch (RuntimeException e) {
                    log.warn("BingoScape stream listener failed", e);
                    if (!handle.isCancelled()) {
                        listener.onClosed(ApiResponses.invalidResponse(response.code()));
                    }
                }
            }
        });
    }

    /**
     * Loads a bingo unconditionally.
     */
    public void refreshBingoBoard(UUID bingoId, Consumer<Bingo> onSuccess, Consumer<ApiError> onError) {
        refreshBingoBoard(bingoId, null, "", onSuccess, null, onError);
    }

    /**
     * Reloads a bingo, asking the server whether it changed since {@code current} was received. A 304 calls
     * {@code onNotModified} (when not null) and nothing else, so the caller keeps its copy and runs no diff.
     * The board endpoint is rate limited to 60 requests a minute per user, which 304s count against too.
     *
     * @param current   the copy the caller holds; the ETag is only sent if it came from the previous response
     * @param teamScope identifies the team the board is viewed as; another team never reuses an ETag
     */
    public void refreshBingoBoard(UUID bingoId, Bingo current, String teamScope, Consumer<Bingo> onSuccess,
                                  Runnable onNotModified, Consumer<ApiError> onError) {
        // Access tokens rotate hourly; a linked account is one identity
        String scope = BoardEtags.scopeOf(config.apiBaseUrl(), isLinked() ? "linked" : apiKey(), teamScope);
        String etag = boardEtags.etagFor(bingoId, scope, current);

        Request.Builder request = new Request.Builder();
        if (etag != null) {
            request.header("If-None-Match", etag);
        }
        String[] responseEtag = new String[1];
        send("/api/runelite/bingos/" + bingoId, null, request, "bingo board",
                json -> gson.fromJson(json, Bingo.class),
                bingo -> {
                    boardEtags.store(bingoId, scope, responseEtag[0], bingo);
                    onSuccess.accept(bingo);
                },
                onError,
                response -> {
                    responseEtag[0] = response.header("ETag");
                    if (response.code() == HTTP_NOT_MODIFIED && etag != null) {
                        if (onNotModified != null) {
                            onNotModified.run();
                        }
                        return true;
                    }
                    return false;
                });
    }

    public void submitTileCompletion(UUID tileId, byte[] screenshotBytes, Consumer<Bingo> onSuccess, Consumer<ApiError> onError) {
        RequestBody body = new MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("image", "screenshot.png", RequestBody.create(MEDIA_TYPE_PNG, screenshotBytes))
                .build();
        send("/api/runelite/tiles/" + tileId + "/submissions", new Request.Builder().post(body), "submission",
                json -> gson.fromJson(json, Bingo.class), onSuccess, onError);
    }

    /**
     * Submits a tile completion automatically with metadata about the source. The server matches the item
     * against the tile's goals; it only auto-approves when the account is the player's RSN.
     */
    public void submitTileAutomatic(UUID tileId, byte[] screenshotBytes, AutoSubmissionMetadata metadata,
                                    Consumer<AutoSubmissionResult> onSuccess, Consumer<ApiError> onError) {
        RequestBody body = new MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("image", "screenshot.png", RequestBody.create(MEDIA_TYPE_PNG, screenshotBytes))
                .addFormDataPart("metadata", gson.toJson(metadata))
                .build();
        send("/api/runelite/tiles/" + tileId + "/auto-submissions", new Request.Builder().post(body),
                "auto-submission", json -> {
                    Bingo bingo = gson.fromJson(json, Bingo.class);
                    AutoSubmissionResult result = gson.fromJson(json, AutoSubmissionResult.class);
                    if (bingo == null || result == null) {
                        return null;
                    }
                    result.setBingo(bingo);
                    return result;
                }, onSuccess, onError);
    }


    // ---------------------------------------------------------------- account link (device flow)

    /** True when the plugin holds a linked account's tokens (they take precedence over an API key). */
    public boolean isLinked() {
        return !ApiKeys.normalize(config.refreshToken()).isEmpty();
    }

    /** True when there is anything to authenticate with: a link or an API key. */
    public boolean hasCredential() {
        return !credential().isEmpty();
    }

    /** Forgets the linked account's tokens on this computer. */
    public void unlink() {
        clearTokens();
    }

    /**
     * "Unlink": ends the link on the server ({@code POST /v1/device/revoke} with the refresh token) and
     * forgets the tokens here whatever the server answers. {@code onDone} gets null when the server ended the
     * link (or there was none), else the error (the device then stays listed on the website).
     */
    public void revokeLink(Consumer<ApiError> onDone) {
        String refreshToken = ApiKeys.normalize(config.refreshToken());
        clearTokens();
        if (refreshToken.isEmpty()) {
            onDone.accept(null);
            return;
        }
        JsonObject body = new JsonObject();
        body.addProperty("refreshToken", refreshToken);
        postWithoutCredential(REVOKE_PATH, body, "revoke link", (status, text) -> {
            if (status >= 200 && status < 300) {
                onDone.accept(null);
            } else {
                onDone.accept(ApiResponses.fromHttp(status, text, null, gson));
            }
        }, onDone);
    }

    /**
     * Starts linking: asks the server for a code the player approves on the website. No credential is sent,
     * but only to a trusted server, since the tokens will come from it.
     */
    public void requestDeviceCode(DeviceCodeRequest request, Consumer<DeviceCode> onSuccess, Consumer<ApiError> onError) {
        JsonObject body = new JsonObject();
        body.addProperty("deviceName", request.getDeviceName());
        if (request.getRsn() != null) {
            body.addProperty("rsn", request.getRsn());
        }
        if (request.getAccountHash() != null) {
            body.addProperty("accountHash", request.getAccountHash());
        }
        postWithoutCredential(DEVICE_CODE_PATH, body, "device code", (status, text) -> {
            if (status < 200 || status >= 300) {
                onError.accept(ApiResponses.fromHttp(status, text, null, gson));
                return;
            }
            DeviceCode code = parseQuietly(text, DeviceCode.class);
            if (code == null || code.getDeviceCode() == null || code.getUserCode() == null) {
                onError.accept(ApiResponses.invalidResponse(status));
                return;
            }
            onSuccess.accept(code);
        }, onError);
    }

    /**
     * One poll for the link's tokens. When approved the tokens are stored and the legacy API key cleared.
     * The result is never null; network and server problems are {@link DevicePollResult.Status#ERROR}.
     */
    public void pollDeviceToken(String deviceCode, Consumer<DevicePollResult> onResult) {
        JsonObject body = new JsonObject();
        body.addProperty("deviceCode", deviceCode);
        postWithoutCredential(DEVICE_TOKEN_PATH, body, "device token", (status, text) -> {
            DeviceTokenResponse answer = parseQuietly(text, DeviceTokenResponse.class);
            if (status >= 200 && status < 300) {
                if (answer == null || isBlank(answer.getAccessToken()) || isBlank(answer.getRefreshToken())) {
                    onResult.accept(DevicePollResult.error(ApiResponses.invalidResponse(status)));
                    return;
                }
                storeTokens(answer);
                config.apiKey("");
                onResult.accept(DevicePollResult.linked(answer.getUser()));
                return;
            }
            String error = answer == null ? null : answer.getError();
            if (status == 400 && error != null) {
                switch (error) {
                    case "authorization_pending":
                        onResult.accept(DevicePollResult.of(DevicePollResult.Status.PENDING));
                        return;
                    case "slow_down":
                        onResult.accept(DevicePollResult.slowDown(answer.getInterval()));
                        return;
                    case "access_denied":
                        onResult.accept(DevicePollResult.of(DevicePollResult.Status.DENIED));
                        return;
                    case "expired_token":
                    case "invalid_grant":
                        onResult.accept(DevicePollResult.of(DevicePollResult.Status.EXPIRED));
                        return;
                    default:
                        break;
                }
            }
            onResult.accept(DevicePollResult.error(ApiResponses.fromHttp(status, text, null, gson)));
        }, error -> onResult.accept(DevicePollResult.error(error)));
    }

    private void storeTokens(DeviceTokenResponse tokens) {
        config.accessToken(tokens.getAccessToken());
        config.refreshToken(tokens.getRefreshToken());
    }

    private void clearTokens() {
        config.accessToken("");
        config.refreshToken("");
    }

    /** A request that waits for the running refresh. */
    private static final class RefreshWaiter {
        final Consumer<String> retry;
        final Consumer<ApiError> onError;

        RefreshWaiter(Consumer<String> retry, Consumer<ApiError> onError) {
            this.retry = retry;
            this.onError = onError;
        }
    }

    /**
     * Gets a fresh access token after {@code usedToken} was answered token_expired: retries at once when
     * another request already refreshed, waits when a refresh is running, else refreshes. A refused refresh
     * ends the link.
     */
    private void afterRefresh(String usedToken, Consumer<String> retry, Consumer<ApiError> onError) {
        String current;
        boolean start = false;
        synchronized (refreshLock) {
            current = ApiKeys.normalize(config.accessToken());
            if (current.isEmpty() || current.equals(usedToken)) {
                refreshWaiters.add(new RefreshWaiter(retry, onError));
                if (!refreshing) {
                    refreshing = true;
                    start = true;
                }
                current = null;
            }
        }
        if (current != null) {
            retry.accept(current);
            return;
        }
        if (!start) {
            return;
        }
        String refreshToken = ApiKeys.normalize(config.refreshToken());
        if (refreshToken.isEmpty()) {
            finishRefresh(null, ApiResponses.linkEnded());
            return;
        }
        JsonObject body = new JsonObject();
        body.addProperty("refreshToken", refreshToken);
        postWithoutCredential(DEVICE_REFRESH_PATH, body, "refresh", (status, text) -> {
            DeviceTokenResponse answer = parseQuietly(text, DeviceTokenResponse.class);
            if (status >= 200 && status < 300 && answer != null
                    && !isBlank(answer.getAccessToken()) && !isBlank(answer.getRefreshToken())) {
                storeTokens(answer);
                finishRefresh(answer.getAccessToken(), null);
            } else if (status == 400) {
                log.warn("BingoScape refused the refresh token ({}); the link has ended", answer == null ? null : answer.getError());
                clearTokens();
                finishRefresh(null, ApiResponses.linkEnded());
            } else {
                finishRefresh(null, ApiResponses.fromHttp(status, text, null, gson));
            }
        }, error -> finishRefresh(null, error));
    }

    private void finishRefresh(String accessToken, ApiError error) {
        List<RefreshWaiter> waiters;
        synchronized (refreshLock) {
            waiters = new ArrayList<>(refreshWaiters);
            refreshWaiters.clear();
            refreshing = false;
        }
        for (RefreshWaiter waiter : waiters) {
            if (accessToken != null) {
                waiter.retry.accept(accessToken);
            } else {
                waiter.onError.accept(error);
            }
        }
    }

    /** POSTs JSON without a credential (device flow); {@code onAnswer} gets the status and body text. */
    private void postWithoutCredential(String path, JsonObject body, String label, BiConsumer<Integer, String> onAnswer,
                                       Consumer<ApiError> onError) {
        HttpUrl url = trustedUrl(path, onError);
        if (url == null) {
            return;
        }
        Request request = new Request.Builder()
                .url(url)
                .post(RequestBody.create(MEDIA_TYPE_JSON, gson.toJson(body)))
                .header(PLUGIN_VERSION_HEADER, PluginVersion.VERSION)
                .build();
        httpClient.newCall(request).enqueue(new Callback() {
            @Override
            public void onFailure(Call call, IOException e) {
                log.warn("BingoScape {} request failed: {}", label, e.toString());
                onError.accept(ApiResponses.networkFailure(e));
            }

            @Override
            public void onResponse(Call call, Response response) {
                String text;
                try (ResponseBody responseBody = response.body()) {
                    text = responseBody == null ? null : responseBody.string();
                } catch (IOException e) {
                    onError.accept(ApiResponses.networkFailure(e));
                    return;
                }
                onAnswer.accept(response.code(), text);
            }
        });
    }

    private <T> T parseQuietly(String text, Class<T> type) {
        if (text == null || text.trim().isEmpty()) {
            return null;
        }
        try {
            return gson.fromJson(text, type);
        } catch (JsonParseException | IllegalStateException e) {
            return null;
        }
    }

    private static boolean isBlank(String text) {
        return text == null || text.trim().isEmpty();
    }

    // ---------------------------------------------------------------- transport

    private String apiKey() {
        return ApiKeys.normalize(config.apiKey());
    }

    /** The access token of a linked account, else the legacy API key; "" when there is neither. */
    private String credential() {
        if (isLinked()) {
            return ApiKeys.normalize(config.accessToken());
        }
        return apiKey();
    }

    /** Thrown by a parser when /auth says the key is not valid. */
    private static final class KeyRejected extends RuntimeException {
        private final String reason;

        KeyRejected(String reason) {
            super(null, null, false, false);
            this.reason = reason;
        }
    }

    private <T> void send(String path, Request.Builder request, String label, Function<String, T> parser,
                          Consumer<T> onSuccess, Consumer<ApiError> onError) {
        send(path, null, request, label, parser, onSuccess, onError, response -> false);
    }

    /**
     * Sends a request to the configured server.
     *
     * @param query     adds query parameters, may be null
     * @param intercept sees the raw response first; returning true means it handled it (e.g. a 304)
     */
    private <T> void send(String path, Consumer<HttpUrl.Builder> query, Request.Builder request, String label, Function<String, T> parser,
                          Consumer<T> onSuccess, Consumer<ApiError> onError, Function<Response, Boolean> intercept) {
        String credential = credential();
        if (credential.isEmpty()) {
            onError.accept(ApiResponses.keyMissing());
            return;
        }
        HttpUrl parsedUrl = trustedUrl(path, onError);
        if (parsedUrl == null) {
            return;
        }
        HttpUrl.Builder url = parsedUrl.newBuilder();
        if (query != null) {
            query.accept(url);
        }
        execute(url.build(), request, credential, label, parser, onSuccess, onError, intercept, true);
    }

    /** The URL of {@code path} on the configured server, or null (and {@code onError} called) when it is not trusted. */
    private HttpUrl trustedUrl(String path, Consumer<ApiError> onError) {
        String baseUrl = config.apiBaseUrl() == null ? "" : config.apiBaseUrl().trim();
        if (!config.allowCustomServer() && !ServerTrust.isTrusted(baseUrl)) {
            log.warn("Not sending the API key to untrusted server {}", ServerTrust.hostOf(baseUrl));
            onError.accept(ApiResponses.untrustedServer(baseUrl));
            return null;
        }
        HttpUrl parsedUrl = HttpUrl.parse(stripTrailingSlash(baseUrl) + path);
        if (parsedUrl == null) {
            onError.accept(new ApiError(ApiError.NO_RESPONSE, ApiError.CODE_UNTRUSTED_SERVER,
                    "The Server URL in the plugin settings is not a valid URL.", -1));
        }
        return parsedUrl;
    }

    /**
     * @param mayRefresh whether an expired access token may be refreshed and the request retried (once)
     */
    private <T> void execute(HttpUrl url, Request.Builder request, String credential, String label, Function<String, T> parser,
                             Consumer<T> onSuccess, Consumer<ApiError> onError, Function<Response, Boolean> intercept,
                             boolean mayRefresh) {
        boolean deviceToken = credential.startsWith(ApiKeys.ACCESS_TOKEN_PREFIX);
        Request built = request.url(url)
                .header("Authorization", "Bearer " + credential)
                .header(PLUGIN_VERSION_HEADER, PluginVersion.VERSION)
                .build();

        httpClient.newCall(built).enqueue(new Callback() {
            @Override
            public void onFailure(Call call, IOException e) {
                log.warn("BingoScape {} request failed: {}", label, e.toString());
                onError.accept(ApiResponses.networkFailure(e));
            }

            @Override
            public void onResponse(Call call, Response response) {
                ApiError error;
                T parsed = null;
                try (ResponseBody body = response.body()) {
                    if (intercept.apply(response)) {
                        return;
                    }
                    String text = body == null ? null : body.string();
                    if (!response.isSuccessful()) {
                        error = ApiResponses.fromHttp(response.code(), text, response.header("Retry-After"), gson);
                        if (deviceToken && response.code() == 401) {
                            handleRejectedToken(credential, error, mayRefresh,
                                    fresh -> execute(url, request, fresh, label, parser, onSuccess, onError, intercept, false),
                                    onError);
                            return;
                        }
                        if (response.code() == 401 && "verify key".equals(label)) {
                            error = authError(text, error);
                        }
                        log.warn("BingoScape {} request answered HTTP {} ({}): {}", label, response.code(),
                                error.getCode(), abbreviate(text));
                    } else if (text == null || text.trim().isEmpty()) {
                        error = ApiResponses.invalidResponse(response.code());
                    } else {
                        try {
                            parsed = parser.apply(text);
                            error = parsed == null ? ApiResponses.invalidResponse(response.code()) : null;
                        } catch (KeyRejected rejected) {
                            String code = ApiResponses.keyCodeOfReason(rejected.reason);
                            error = new ApiError(401, code, ApiResponses.keyRejectedMessage(code), -1);
                        } catch (JsonParseException | IllegalStateException | IllegalArgumentException
                                 | ClassCastException e) {
                            log.warn("Unreadable BingoScape {} response: {}", label, e.toString());
                            error = ApiResponses.invalidResponse(response.code());
                        }
                    }
                } catch (IOException e) {
                    log.warn("Reading the BingoScape {} response failed: {}", label, e.toString());
                    error = ApiResponses.networkFailure(e);
                }
                if (error != null) {
                    onError.accept(error);
                } else {
                    onSuccess.accept(parsed);
                }
            }
        });
    }

    /**
     * A 401 for a device access token: an expired token is refreshed and the request retried (once); any
     * other refusal (device unlinked on the website) ends the link.
     */
    private void handleRejectedToken(String usedToken, ApiError error, boolean mayRefresh, Consumer<String> retry,
                                     Consumer<ApiError> onError) {
        if (ApiError.CODE_TOKEN_EXPIRED.equals(error.getCode())) {
            if (mayRefresh) {
                afterRefresh(usedToken, retry, onError);
            } else {
                // A token just issued is already expired (clock trouble): fail this request, keep the link
                onError.accept(new ApiError(401, ApiError.CODE_TOKEN_EXPIRED,
                        "BingoScape did not accept the renewed login. Try again in a moment.", -1));
            }
            return;
        }
        log.warn("BingoScape refused the access token ({}); the link has ended", error.getCode());
        synchronized (refreshLock) {
            if (usedToken.equals(ApiKeys.normalize(config.accessToken()))) {
                clearTokens();
            }
        }
        onError.accept(ApiResponses.linkEnded());
    }

    /** /auth answers 401 with { valid: false, reason }; read the reason instead of the generic code. */
    private ApiError authError(String body, ApiError fallback) {
        try {
            AuthResult result = gson.fromJson(body, AuthResult.class);
            if (result != null && result.getReason() != null) {
                String code = ApiResponses.keyCodeOfReason(result.getReason());
                return new ApiError(401, code, ApiResponses.keyRejectedMessage(code), -1);
            }
        } catch (JsonParseException | IllegalStateException e) {
            // keep the fallback
        }
        return fallback;
    }

    private static String stripTrailingSlash(String url) {
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }

    private static String abbreviate(String text) {
        if (text == null) {
            return "";
        }
        return text.length() > 300 ? text.substring(0, 300) + "..." : text;
    }
}
