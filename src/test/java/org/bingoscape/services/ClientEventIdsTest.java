package org.bingoscape.services;

import org.junit.Test;

import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

public class ClientEventIdsTest {
    private final UUID tile = UUID.fromString("00000000-0000-4000-8000-000000000001");

    @Test
    public void theSameDropAlwaysGetsTheSameId() {
        assertEquals(ClientEventIds.forDrop(-42L, tile, 4151, 1000),
                ClientEventIds.forDrop(-42L, tile, 4151, 1000));
    }

    @Test
    public void anotherTickTileItemOrAccountGetsAnotherId() {
        String id = ClientEventIds.forDrop(-42L, tile, 4151, 1000);

        assertNotEquals(id, ClientEventIds.forDrop(-42L, tile, 4151, 1001));
        assertNotEquals(id, ClientEventIds.forDrop(-42L, UUID.randomUUID(), 4151, 1000));
        assertNotEquals(id, ClientEventIds.forDrop(-42L, tile, 4152, 1000));
        assertNotEquals(id, ClientEventIds.forDrop(7L, tile, 4151, 1000));
    }

    @Test
    public void theIdFitsTheServersFormat() {
        assertTrue(ClientEventIds.forDrop(-42L, tile, 4151, 1000).matches("^[A-Za-z0-9_.:-]{1,64}$"));
    }
}
