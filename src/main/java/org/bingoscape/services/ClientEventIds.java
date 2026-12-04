package org.bingoscape.services;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

/**
 * Ids for in-game events sent as {@code clientEventId}: the server keeps one submission per player and id,
 * so a drop that is reported twice (a resend, two loot events for the same drop) is only submitted once.
 */
public final class ClientEventIds {
    private ClientEventIds() {
    }

    /** The same account, tile, item and game tick always give the same id. */
    public static String forDrop(long accountHash, UUID tileId, int itemId, int tick) {
        String key = "drop:" + accountHash + ":" + tileId + ":" + itemId + ":" + tick;
        return UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8)).toString();
    }
}
