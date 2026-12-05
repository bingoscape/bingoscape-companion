package org.bingoscape.services;

/** Helpers for the API key the player pastes into the config. */
public final class ApiKeys {
    /** Every BingoScape API key starts with this. */
    public static final String PREFIX = "bsn_";
    /** Access tokens of a linked account (device flow) start with this. */
    public static final String ACCESS_TOKEN_PREFIX = "bsa_";

    private ApiKeys() {
    }

    /** The key without surrounding whitespace (pasting often adds a space or newline); "" for null. */
    public static String normalize(String key) {
        return key == null ? "" : key.trim();
    }

    /** False for a non-empty key that does not look like a BingoScape key (wrong text pasted). */
    public static boolean looksLikeKey(String key) {
        String normalized = normalize(key);
        return normalized.isEmpty() || normalized.startsWith(PREFIX);
    }
}
