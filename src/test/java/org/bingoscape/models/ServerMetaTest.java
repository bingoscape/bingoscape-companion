package org.bingoscape.models;

import com.google.gson.Gson;
import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ServerMetaTest {
    private static ServerMeta meta(String json) {
        return new Gson().fromJson(json, ServerMeta.class);
    }

    @Test
    public void anOlderPluginThanTheMinimumNeedsAnUpdate() {
        ServerMeta meta = meta("{\"apiVersion\":1,\"minPluginVersion\":\"1.5.0\"}");

        assertTrue(meta.requiresUpdate("1.4.0"));
        assertTrue(meta.requiresUpdate("1.4.9"));
        assertFalse(meta.requiresUpdate("1.5.0"));
        assertFalse(meta.requiresUpdate("1.10.0"));
        assertFalse(meta.requiresUpdate("2.0"));
    }

    @Test
    public void aMissingOrUnreadableMinimumNeverBlocks() {
        assertFalse(meta("{\"apiVersion\":1}").requiresUpdate("1.0.0"));
        assertFalse(meta("{\"minPluginVersion\":\"latest\"}").requiresUpdate("1.0.0"));
        assertFalse(meta("{\"minPluginVersion\":\"1.5.0\"}").requiresUpdate("dev"));
    }

    @Test
    public void readsWhetherTheServerCanRevokeALink() {
        assertTrue(meta("{\"features\":{\"deviceRevoke\":true}}").supportsDeviceRevoke());
        assertFalse(meta("{\"features\":{\"stream\":true}}").supportsDeviceRevoke());
    }
}
