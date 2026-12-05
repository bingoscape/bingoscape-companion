package org.bingoscape.models;

/**
 * Error from a BingoScape API call: the HTTP status, a machine-readable code and a message written for the
 * player (never a raw HTTP response), so callers don't have to parse messages.
 */
public class ApiError {
    public static final int HTTP_LOCKED = 423;
    /** Status used when no HTTP response was received (network failure, missing API key, untrusted server). */
    public static final int NO_RESPONSE = 0;

    /** No API key is configured. */
    public static final String CODE_KEY_MISSING = "key_missing";
    /** The server refused the key: unknown, revoked or expired. */
    public static final String CODE_KEY_UNKNOWN = "key_unknown";
    public static final String CODE_KEY_REVOKED = "key_revoked";
    public static final String CODE_KEY_EXPIRED = "key_expired";
    /** The key works but may not do this (a read-only key on a submission). */
    public static final String CODE_KEY_MISSING_SCOPE = "key_missing_scope";
    /** The configured base URL is not a BingoScape server; the key was not sent. */
    public static final String CODE_UNTRUSTED_SERVER = "untrusted_server";
    /** The server could not be reached. */
    public static final String CODE_NETWORK = "network";
    /** The server answered with something the plugin could not read. */
    public static final String CODE_INVALID_RESPONSE = "invalid_response";
    public static final String CODE_RATE_LIMITED = "RATE_LIMITED";
    /** A device access token is past its hour; the plugin refreshes it (never shown to the player). */
    public static final String CODE_TOKEN_EXPIRED = "token_expired";
    /** The account link ended (unlinked on the website, or the refresh token was refused): link again. */
    public static final String CODE_LINK_ENDED = "link_ended";
    /** This plugin version is older than the server supports (426, or the minimum in /v1/meta): update it. */
    public static final String CODE_UPDATE_REQUIRED = "plugin_update_required";

    private final int statusCode;
    private final String code;
    private final String message;
    private final long retryAfterSeconds;

    public ApiError(int statusCode, String message) {
        this(statusCode, null, message, -1);
    }

    /** @param retryAfterSeconds value of the Retry-After header, or -1 when absent */
    public ApiError(int statusCode, String message, long retryAfterSeconds) {
        this(statusCode, null, message, retryAfterSeconds);
    }

    public ApiError(int statusCode, String code, String message, long retryAfterSeconds) {
        this.statusCode = statusCode;
        this.code = code;
        this.retryAfterSeconds = retryAfterSeconds;
        this.message = message != null ? message : "HTTP " + statusCode + " Error";
    }

    public int getStatusCode() {
        return statusCode;
    }

    /** The server's or the plugin's error code, or null when there is none. */
    public String getCode() {
        return code;
    }

    public String getMessage() {
        return message;
    }

    public long getRetryAfterSeconds() {
        return retryAfterSeconds;
    }

    public boolean isLocked() {
        return statusCode == HTTP_LOCKED;
    }

    /** True when the key or link itself is the problem (missing, unknown, revoked, expired, link ended): no request can work. */
    public boolean isKeyRejected() {
        return CODE_KEY_MISSING.equals(code) || CODE_KEY_UNKNOWN.equals(code) || CODE_KEY_REVOKED.equals(code)
                || CODE_KEY_EXPIRED.equals(code) || CODE_LINK_ENDED.equals(code) || (statusCode == 401 && code == null);
    }

    @Override
    public String toString() {
        return message;
    }
}
