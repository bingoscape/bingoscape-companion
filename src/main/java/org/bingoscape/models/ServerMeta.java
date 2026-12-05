package org.bingoscape.models;

import lombok.Data;
import org.bingoscape.services.PluginVersions;

/** Answer of {@code GET /api/runelite/v1/meta}: what the server supports. Unknown fields are ignored. */
@Data
public class ServerMeta {
    private int apiVersion;
    private String minPluginVersion;
    /** The server refuses older plugins (426 plugin_update_required), not only advertises the minimum. */
    private boolean minPluginVersionEnforced;
    private Features features;

    @Data
    public static class Features {
        private boolean deviceLink;
        private boolean feed;
        private boolean stream;
        private boolean deviceRevoke;
    }

    /** True when {@code /v1/stream} pushes the team feed. */
    public boolean supportsStream() {
        return features != null && features.isStream();
    }

    /** True when {@code /v1/feed} returns drops and completions in one poll. */
    public boolean supportsFeed() {
        return features != null && features.isFeed();
    }

    /** True when {@code /v1/device/revoke} ends a link on the server. */
    public boolean supportsDeviceRevoke() {
        return features != null && features.isDeviceRevoke();
    }

    /** True when {@code pluginVersion} is older than the server's minimum; never for an unreadable minimum. */
    public boolean requiresUpdate(String pluginVersion) {
        return PluginVersions.isOutdated(pluginVersion, minPluginVersion);
    }
}
