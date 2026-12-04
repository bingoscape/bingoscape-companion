package org.bingoscape.ui;

import org.bingoscape.models.ApiError;
import org.bingoscape.models.User;
import org.bingoscape.services.ApiResponses;
import org.junit.Test;

import java.io.IOException;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class ConnectionStatusTest {
    private static User user(String name, String rsn) {
        User user = new User();
        user.setName(name);
        user.setRunescapeName(rsn);
        return user;
    }

    @Test
    public void connectedShowsNameRsnAndTeam() {
        ConnectionStatus status = ConnectionStatus.connected(user("kaffeed", "Iron Kaff"));

        assertEquals("Connected as kaffeed (RSN Iron Kaff) · Team Red", status.headline("Red"));
        assertFalse(status.isProblem());
    }

    @Test
    public void connectedWithoutRsnOrTeamLeavesThemOut() {
        ConnectionStatus status = ConnectionStatus.connected(user("kaffeed", null));

        assertEquals("Connected as kaffeed", status.headline(null));
    }

    @Test
    public void notConfiguredAsksForAKey() {
        ConnectionStatus status = ConnectionStatus.notConfigured();

        assertEquals("Not connected", status.headline(null));
        assertTrue(status.detail().contains("API Key"));
        assertTrue(status.isProblem());
    }

    @Test
    public void aRevokedKeySaysSo() {
        ApiError error = new ApiError(401, ApiError.CODE_KEY_REVOKED, ApiResponses.keyRejectedMessage("key_revoked"), -1);

        ConnectionStatus status = ConnectionStatus.fromError(error);

        assertEquals("API key revoked", status.headline(null));
        assertEquals(error.getMessage(), status.detail());
    }

    @Test
    public void anExpiredOrUnknownKeyHasItsOwnHeadline() {
        assertEquals("API key expired", ConnectionStatus.fromError(
                new ApiError(401, ApiError.CODE_KEY_EXPIRED, "x", -1)).headline(null));
        assertEquals("API key not recognised", ConnectionStatus.fromError(
                new ApiError(401, ApiError.CODE_KEY_UNKNOWN, "x", -1)).headline(null));
    }

    @Test
    public void networkProblemsAreNotBlamedOnTheKey() {
        ConnectionStatus status = ConnectionStatus.fromError(ApiResponses.networkFailure(new IOException()));

        assertEquals("BingoScape unreachable", status.headline(null));
    }

    @Test
    public void anUntrustedServerIsExplained() {
        ConnectionStatus status = ConnectionStatus.fromError(ApiResponses.untrustedServer("https://evil.test"));

        assertEquals("Server URL not trusted", status.headline(null));
        assertTrue(status.detail().contains("evil.test"));
    }

    @Test
    public void eventsMessageExplainsAnEmptyList() {
        ConnectionStatus connected = ConnectionStatus.connected(user("a", "A"));

        assertTrue(connected.emptyEventsMessage().contains("not in any active event"));
        assertEquals(ConnectionStatus.notConfigured().detail(), ConnectionStatus.notConfigured().emptyEventsMessage());
    }

    @Test
    public void warnsWhenTheGameAccountIsNotTheProfileRsn() {
        ConnectionStatus status = ConnectionStatus.connected(user("a", "Iron_Kaff"));

        assertNull(status.accountWarning("iron kaff"));
        assertNull(status.accountWarning(null));
        assertTrue(status.accountWarning("Alt Account").contains("Iron_Kaff"));
    }

    @Test
    public void warnsWhenTheProfileHasNoRsn() {
        ConnectionStatus status = ConnectionStatus.connected(user("a", null));

        assertTrue(status.accountWarning("Main").contains("RSN"));
    }
}
