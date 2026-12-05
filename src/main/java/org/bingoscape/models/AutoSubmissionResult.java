package org.bingoscape.models;

import lombok.Data;

/**
 * Answer of an auto-submission: the refreshed board plus what the server decided about the submission.
 */
@Data
public class AutoSubmissionResult {
    private Bingo bingo;
    private String submissionId;
    private boolean autoApproved;
    /**
     * Why an item that matched a goal was left for review instead of auto-approved: {@code rsn_mismatch},
     * {@code no_profile_rsn} or {@code no_plugin_rsn}. Null when approved or when no goal matched.
     */
    private String autoMatchReason;
    /** True when the server already had this drop (same clientEventId) and returned the first submission. */
    private boolean duplicate;
}
