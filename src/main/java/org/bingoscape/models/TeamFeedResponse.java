package org.bingoscape.models;

import lombok.Data;

import java.util.List;

/**
 * Response of the unified team feed ({@code GET /api/runelite/v1/feed}) and the data of a stream
 * {@code feed} event: teammates' drops and the team's completions behind one cursor.
 */
@Data
public class TeamFeedResponse {
    private String cursor;
    private boolean hasMore;
    private boolean resync;
    private long pollIntervalMs;
    private List<TeamDropsResponse.Drop> drops;
    private List<TeamCompletionsResponse.Completion> completions;
}
