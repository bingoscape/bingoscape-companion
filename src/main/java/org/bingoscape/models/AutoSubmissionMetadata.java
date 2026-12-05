package org.bingoscape.models;

import lombok.Builder;
import lombok.Data;

/**
 * Metadata for automatic tile submissions from the plugin.
 * Contains contextual information about where and how the submission was triggered.
 */
@Data
@Builder
public class AutoSubmissionMetadata {
    /**
     * The NPC ID that dropped the item (nullable for non-NPC sources).
     */
    private Integer npcId;

    /**
     * The name of the source (NPC name, activity name, etc.).
     */
    private String sourceName;

    /**
     * The OSRS item ID that triggered the automatic submission.
     */
    private Integer itemId;

    /**
     * The quantity of the item obtained (for stackable items).
     */
    private Integer quantity;

    /**
     * The RuneScape account name of the logged-in player at time of submission.
     */
    private String accountName;

    /**
     * RuneLite {@code client.getAccountHash()} of the logged-in account, as text (a JSON number would lose
     * precision on the server). Null when not logged in.
     */
    private String accountHash;

    /**
     * Identifies the in-game event this submission is for, so a resend is recognised by the server and
     * answered with the first submission instead of creating another one.
     */
    private String clientEventId;

    /**
     * The type of source (e.g., "NPC loot", "Pickpocket", "Event reward").
     */
    private String sourceType;

    /**
     * World X coordinate where the drop was acquired.
     */
    private Integer worldX;

    /**
     * World Y coordinate where the drop was acquired.
     */
    private Integer worldY;

    /**
     * Plane/floor level (0-3 typically).
     */
    private Integer plane;

    /**
     * World/server number the player was on.
     */
    private Integer worldNumber;

    /**
     * Region ID calculated from coordinates.
     */
    private Integer regionId;
}
