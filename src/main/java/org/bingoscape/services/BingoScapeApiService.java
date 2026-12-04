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
import org.bingoscape.models.EventData;
import org.bingoscape.models.TeamCompletionsResponse;
import org.bingoscape.models.TeamDropsResponse;

import javax.inject.Inject;
import javax.inject.Singleton;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Talks to the BingoScape RuneLite API. Every call goes through {@link #send}: it only sends the key to a
 * trusted server ({@link ServerTrust}), adds the key and the plugin version header, and turns every failure
 * (network, HTTP status, unreadable body) into an {@link ApiError} with a message for the player.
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
        String scope = BoardEtags.scopeOf(config.apiBaseUrl(), apiKey(), teamScope);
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

    // ---------------------------------------------------------------- transport

    private String apiKey() {
        return ApiKeys.normalize(config.apiKey());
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
        String key = apiKey();
        if (key.isEmpty()) {
            onError.accept(ApiResponses.keyMissing());
            return;
        }
        String baseUrl = config.apiBaseUrl() == null ? "" : config.apiBaseUrl().trim();
        if (!config.allowCustomServer() && !ServerTrust.isTrusted(baseUrl)) {
            log.warn("Not sending the API key to untrusted server {}", ServerTrust.hostOf(baseUrl));
            onError.accept(ApiResponses.untrustedServer(baseUrl));
            return;
        }
        HttpUrl parsedUrl = HttpUrl.parse(stripTrailingSlash(baseUrl) + path);
        if (parsedUrl == null) {
            onError.accept(new ApiError(ApiError.NO_RESPONSE, ApiError.CODE_UNTRUSTED_SERVER,
                    "The Server URL in the plugin settings is not a valid URL.", -1));
            return;
        }

        HttpUrl.Builder url = parsedUrl.newBuilder();
        if (query != null) {
            query.accept(url);
        }
        Request built = request.url(url.build())
                .header("Authorization", "Bearer " + key)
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
