package org.bingoscape;

/**
 * The plugin version sent to BingoScape in the {@code X-BingoScape-Plugin} header, so the server can tell
 * which plugin versions are still in use. Bump it with every release that changes how the plugin talks to
 * the server.
 */
public final class PluginVersion {
    public static final String VERSION = "1.1.0";

    private PluginVersion() {
    }
}
