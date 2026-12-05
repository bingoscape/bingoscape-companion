package org.bingoscape.services;

import okhttp3.HttpUrl;

import java.util.Set;

/**
 * Which servers may receive the API key. The base URL is a plain config field, so without this check a
 * phishing guide ("set the URL to ...") could collect keys.
 */
public final class ServerTrust {
    private static final Set<String> TRUSTED_HOSTS = Set.of("bingoscape.org", "staging.bingoscape.org");
    private static final Set<String> LOCAL_HOSTS = Set.of("localhost", "127.0.0.1", "::1", "[::1]");

    private ServerTrust() {
    }

    /** True for https on the BingoScape hosts, and for any scheme on localhost (development). */
    public static boolean isTrusted(String baseUrl) {
        HttpUrl url = baseUrl == null ? null : HttpUrl.parse(baseUrl.trim());
        if (url == null) {
            return false;
        }
        String host = url.host().toLowerCase();
        if (LOCAL_HOSTS.contains(host)) {
            return true;
        }
        return url.isHttps() && TRUSTED_HOSTS.contains(host);
    }

    /** The host of a base URL for messages, or the raw text when it does not parse. */
    public static String hostOf(String baseUrl) {
        HttpUrl url = baseUrl == null ? null : HttpUrl.parse(baseUrl.trim());
        return url == null ? String.valueOf(baseUrl) : url.host();
    }
}
