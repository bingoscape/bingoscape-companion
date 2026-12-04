package org.bingoscape.models;

import lombok.Data;

/** Answer of {@code GET /api/runelite/v1/meta}: what the server supports. Unknown fields are ignored. */
@Data
public class ServerMeta {
    private int apiVersion;
    private String minPluginVersion;
    private Features features;

    @Data
    public static class Features {
        private boolean deviceLink;
        private boolean feed;
        private boolean stream;
    }

    /** True when {@code /v1/stream} pushes the team feed. */
    public boolean supportsStream() {
        return features != null && features.isStream();
    }

    /** True when {@code /v1/feed} returns drops and completions in one poll. */
    public boolean supportsFeed() {
        return features != null && features.isFeed();
    }
}
