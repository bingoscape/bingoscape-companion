package org.bingoscape.services;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ServerTrustTest {
    @Test
    public void theBingoScapeServersAreTrustedOverHttps() {
        assertTrue(ServerTrust.isTrusted("https://bingoscape.org"));
        assertTrue(ServerTrust.isTrusted("https://staging.bingoscape.org/"));
        assertTrue(ServerTrust.isTrusted(" https://BingoScape.org "));
    }

    @Test
    public void localhostIsTrustedForDevelopment() {
        assertTrue(ServerTrust.isTrusted("http://localhost:3000"));
        assertTrue(ServerTrust.isTrusted("http://127.0.0.1:3000"));
    }

    @Test
    public void otherHostsAndPlainHttpAreNot() {
        assertFalse(ServerTrust.isTrusted("http://bingoscape.org"));
        assertFalse(ServerTrust.isTrusted("https://bingoscape.org.evil.com"));
        assertFalse(ServerTrust.isTrusted("https://evilbingoscape.org"));
        assertFalse(ServerTrust.isTrusted("not a url"));
        assertFalse(ServerTrust.isTrusted(null));
    }
}
