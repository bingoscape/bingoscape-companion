package org.bingoscape.services;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import org.bingoscape.models.ApiError;
import org.bingoscape.models.ErrorResponse;

import java.io.IOException;

/**
 * Turns HTTP outcomes into {@link ApiError}s with messages for the player. Raw responses and bodies only go
 * to the log, never to chat or the panel.
 */
public final class ApiResponses {
    static final String KEY_HELP = "Create a new key on bingoscape.org (Profile > RuneLite) and paste it in the plugin settings.";

    private ApiResponses() {
    }

    public static ApiError networkFailure(IOException e) {
        return new ApiError(ApiError.NO_RESPONSE, ApiError.CODE_NETWORK,
                "Could not reach BingoScape. Check your internet connection and try again.", -1);
    }

    public static ApiError keyMissing() {
        return new ApiError(ApiError.NO_RESPONSE, ApiError.CODE_KEY_MISSING,
                "Not connected. Press 'Link account' in the BingoScape panel.", -1);
    }

    /** The account link ended: the device was unlinked on the website or its refresh token was refused. */
    public static ApiError linkEnded() {
        return new ApiError(401, ApiError.CODE_LINK_ENDED,
                "Your BingoScape link has ended. Press 'Link account' in the BingoScape panel to link again.", -1);
    }

    public static ApiError untrustedServer(String baseUrl) {
        return new ApiError(ApiError.NO_RESPONSE, ApiError.CODE_UNTRUSTED_SERVER,
                "Your API key was not sent: " + ServerTrust.hostOf(baseUrl) + " is not a BingoScape server. "
                        + "Reset 'Server URL' to https://bingoscape.org in the plugin settings.", -1);
    }

    /** This plugin is older than {@code minVersion} (may be null when unknown). */
    public static ApiError updateRequired(int status, String minVersion) {
        return new ApiError(status, ApiError.CODE_UPDATE_REQUIRED, updateRequiredMessage(minVersion), -1);
    }

    public static String updateRequiredMessage(String minVersion) {
        String version = minVersion == null || minVersion.trim().isEmpty() ? "the latest version" : "version " + minVersion + " or newer";
        return "This BingoScape plugin is too old. Update it to " + version
                + " (RuneLite > Plugin Hub, or restart RuneLite to update).";
    }

    public static ApiError invalidResponse(int status) {
        return new ApiError(status, ApiError.CODE_INVALID_RESPONSE,
                "BingoScape sent an answer the plugin could not read. Try again later or update the plugin.", -1);
    }

    /** Message for a refused key by its reason code (key_* or the /auth {@code reason}). */
    public static String keyRejectedMessage(String code) {
        if (ApiError.CODE_KEY_REVOKED.equals(code) || "revoked".equals(code)) {
            return "Your BingoScape API key was revoked. " + KEY_HELP;
        }
        if (ApiError.CODE_KEY_EXPIRED.equals(code) || "expired".equals(code)) {
            return "Your BingoScape API key has expired. " + KEY_HELP;
        }
        return "BingoScape does not know this API key. Check that you pasted the whole key, or " + KEY_HELP.toLowerCase();
    }

    /** Normalises the /auth {@code reason} (unknown, revoked, expired) to a key_* code. */
    public static String keyCodeOfReason(String reason) {
        if (reason == null) {
            return ApiError.CODE_KEY_UNKNOWN;
        }
        return reason.startsWith("key_") ? reason : "key_" + reason;
    }

    /**
     * The error for an unsuccessful HTTP answer.
     *
     * @param body       the response body, may be null or not JSON
     * @param retryAfter the Retry-After header, may be null
     */
    public static ApiError fromHttp(int status, String body, String retryAfter, Gson gson) {
        ErrorResponse parsed = parseError(body, gson);
        String code = parsed == null ? null : parsed.getCode();
        String serverMessage = parsed == null ? null : parsed.getError();
        long retryAfterSeconds = parseRetryAfter(retryAfter);

        if (status == 426 || ApiError.CODE_UPDATE_REQUIRED.equals(code)) {
            return updateRequired(status, parsed == null ? null : parsed.getMinPluginVersion());
        }
        if (status == 401) {
            String keyCode = code != null ? code : ApiError.CODE_KEY_UNKNOWN;
            return new ApiError(status, keyCode, keyRejectedMessage(keyCode), retryAfterSeconds);
        }
        if (ApiError.CODE_KEY_MISSING_SCOPE.equals(code)) {
            return new ApiError(status, code,
                    "Your API key is read-only and cannot submit. Create a key without 'Read-only' on bingoscape.org.",
                    retryAfterSeconds);
        }
        if (status == 429) {
            String when = retryAfterSeconds > 0 ? "in " + retryAfterSeconds + " seconds" : "in a minute";
            return new ApiError(status, code != null ? code : ApiError.CODE_RATE_LIMITED,
                    "BingoScape is receiving too many requests from you. Try again " + when + ".", retryAfterSeconds);
        }
        if (status >= 500) {
            return new ApiError(status, code,
                    "BingoScape is having problems (HTTP " + status + "). Try again later.", retryAfterSeconds);
        }
        if (serverMessage != null && !serverMessage.trim().isEmpty()) {
            // 4xx errors of the RuneLite routes are written for the player (locked board, tier locked, ...)
            return new ApiError(status, code, serverMessage, retryAfterSeconds);
        }
        return new ApiError(status, code, "BingoScape refused the request (HTTP " + status + ").", retryAfterSeconds);
    }

    private static ErrorResponse parseError(String body, Gson gson) {
        if (body == null || body.trim().isEmpty()) {
            return null;
        }
        try {
            return gson.fromJson(body, ErrorResponse.class);
        } catch (JsonParseException | IllegalStateException e) {
            return null;
        }
    }

    static long parseRetryAfter(String header) {
        if (header == null) {
            return -1;
        }
        try {
            return Math.max(0, Long.parseLong(header.trim()));
        } catch (NumberFormatException e) {
            return -1; // HTTP-date form is not supported
        }
    }
}
