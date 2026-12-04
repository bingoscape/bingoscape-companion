package org.bingoscape.models;

import lombok.Data;

/** Answer of {@code GET /api/runelite/v1/me}: who the credential belongs to. Events are not read yet. */
@Data
public class MeResponse {
    private User user;
}
