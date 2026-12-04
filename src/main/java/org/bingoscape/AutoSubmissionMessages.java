package org.bingoscape;

import org.bingoscape.models.ApiError;
import org.bingoscape.models.AutoSubmissionResult;

/** Chat messages about the outcome of an auto-submission. */
public final class AutoSubmissionMessages {
    private AutoSubmissionMessages() {
    }

    public static String forResult(String itemName, AutoSubmissionResult result) {
        if (result.isAutoApproved()) {
            return "Auto-submitted " + itemName + ": approved.";
        }
        String reason = result.getAutoMatchReason();
        String prefix = "Auto-submitted " + itemName + " for review";
        if ("rsn_mismatch".equals(reason)) {
            return prefix + ": this account is not the RSN on your BingoScape profile.";
        }
        if ("no_profile_rsn".equals(reason)) {
            return prefix + ": set your RSN on your bingoscape.org profile to get drops approved automatically.";
        }
        return prefix + ".";
    }

    public static String forFailure(String itemName, ApiError error) {
        return "Auto-submission of " + itemName + " failed: " + error.getMessage();
    }
}
