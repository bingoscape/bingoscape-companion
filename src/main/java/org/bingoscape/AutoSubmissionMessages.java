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
        if ("no_plugin_rsn".equals(reason)) {
            return prefix + ": the plugin could not read your account name.";
        }
        if ("account_not_linked".equals(reason)) {
            return prefix + ": this game account is not linked to you. Link it at bingoscape.org/profile/runelite "
                    + "to get its drops approved automatically.";
        }
        if ("account_of_other_user".equals(reason)) {
            return prefix + ": this game account is linked to another player.";
        }
        if ("duplicate_image".equals(reason)) {
            return prefix + ": the same screenshot was already submitted in this event.";
        }
        // Reasons a newer server may add still read as a plain review.
        return prefix + ".";
    }

    public static String forFailure(String itemName, ApiError error) {
        return "Auto-submission of " + itemName + " failed: " + error.getMessage();
    }
}
