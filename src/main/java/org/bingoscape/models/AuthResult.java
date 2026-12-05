package org.bingoscape.models;

import lombok.Data;

/** Answer of {@code POST /api/runelite/auth}: who the API key belongs to. */
@Data
public class AuthResult {
    private boolean valid;
    /** Why the key was refused (unknown, revoked, expired); null when valid. */
    private String reason;
    private User user;
}
