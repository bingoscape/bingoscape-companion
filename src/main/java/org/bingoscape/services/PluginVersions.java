package org.bingoscape.services;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Compares plugin versions like the server does (major.minor.patch, missing parts are 0, a "-SNAPSHOT"
 * style suffix is ignored). A version that cannot be read never counts as outdated.
 */
public final class PluginVersions {
    private static final Pattern VERSION = Pattern.compile("^(\\d+)(?:\\.(\\d+))?(?:\\.(\\d+))?(?:[-+].*)?$");

    private PluginVersions() {
    }

    /** True when {@code version} is older than {@code min}; false when either cannot be read. */
    public static boolean isOutdated(String version, String min) {
        int[] have = parts(version);
        int[] need = parts(min);
        if (have == null || need == null) {
            return false;
        }
        for (int i = 0; i < 3; i++) {
            if (have[i] != need[i]) {
                return have[i] < need[i];
            }
        }
        return false;
    }

    private static int[] parts(String version) {
        if (version == null) {
            return null;
        }
        Matcher m = VERSION.matcher(version.trim());
        if (!m.matches()) {
            return null;
        }
        try {
            return new int[]{Integer.parseInt(m.group(1)), part(m.group(2)), part(m.group(3))};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static int part(String group) {
        return group == null ? 0 : Integer.parseInt(group);
    }
}
