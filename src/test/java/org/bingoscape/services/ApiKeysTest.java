package org.bingoscape.services;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ApiKeysTest {
    @Test
    public void pastedWhitespaceIsRemoved() {
        assertEquals("bsn_abc", ApiKeys.normalize("  bsn_abc\n"));
        assertEquals("", ApiKeys.normalize(null));
    }

    @Test
    public void onlyKeysWithTheBsnPrefixLookRight() {
        assertTrue(ApiKeys.looksLikeKey(" bsn_abc"));
        assertTrue(ApiKeys.looksLikeKey(""));
        assertFalse(ApiKeys.looksLikeKey("my password"));
    }
}
