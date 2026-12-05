package org.bingoscape;

import org.bingoscape.models.ApiError;
import org.bingoscape.models.AutoSubmissionResult;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class AutoSubmissionMessagesTest {
    private static AutoSubmissionResult result(boolean approved, String reason) {
        AutoSubmissionResult result = new AutoSubmissionResult();
        result.setAutoApproved(approved);
        result.setAutoMatchReason(reason);
        return result;
    }

    @Test
    public void anApprovedDropSaysSo() {
        assertEquals("Auto-submitted Abyssal whip: approved.",
                AutoSubmissionMessages.forResult("Abyssal whip", result(true, null)));
    }

    @Test
    public void aDropFromAnotherAccountExplainsTheReview() {
        String message = AutoSubmissionMessages.forResult("Abyssal whip", result(false, "rsn_mismatch"));

        assertTrue(message, message.startsWith("Auto-submitted Abyssal whip for review"));
        assertTrue(message, message.contains("not the RSN on your BingoScape profile"));
    }

    @Test
    public void aMissingProfileRsnTellsWhatToFix() {
        String message = AutoSubmissionMessages.forResult("Abyssal whip", result(false, "no_profile_rsn"));

        assertTrue(message, message.contains("set your RSN"));
    }

    @Test
    public void anUnlinkedGameAccountSaysWhereToLinkIt() {
        String message = AutoSubmissionMessages.forResult("Abyssal whip", result(false, "account_not_linked"));

        assertTrue(message, message.startsWith("Auto-submitted Abyssal whip for review"));
        assertTrue(message, message.contains("not linked"));
        assertTrue(message, message.contains("bingoscape.org/profile/runelite"));
    }

    @Test
    public void anAccountOfAnotherPlayerSaysItIsClaimed() {
        String message = AutoSubmissionMessages.forResult("Abyssal whip", result(false, "account_of_other_user"));

        assertTrue(message, message.startsWith("Auto-submitted Abyssal whip for review"));
        assertTrue(message, message.contains("linked to another player"));
    }

    @Test
    public void aReusedScreenshotSaysSo() {
        String message = AutoSubmissionMessages.forResult("Abyssal whip", result(false, "duplicate_image"));

        assertTrue(message, message.startsWith("Auto-submitted Abyssal whip for review"));
        assertTrue(message, message.contains("screenshot was already submitted"));
    }

    @Test
    public void aMissingAccountNameSaysSo() {
        String message = AutoSubmissionMessages.forResult("Abyssal whip", result(false, "no_plugin_rsn"));

        assertTrue(message, message.contains("could not read your account name"));
    }

    @Test
    public void anUnknownReasonFromANewerServerStillGoesToReview() {
        assertEquals("Auto-submitted Abyssal whip for review.",
                AutoSubmissionMessages.forResult("Abyssal whip", result(false, "something_new")));
    }

    @Test
    public void anUnmatchedDropGoesToReview() {
        assertEquals("Auto-submitted Abyssal whip for review.",
                AutoSubmissionMessages.forResult("Abyssal whip", result(false, null)));
    }

    @Test
    public void aFailureNamesTheItemAndTheReason() {
        ApiError error = new ApiError(403, null, "This board is locked", -1);

        assertEquals("Auto-submission of Abyssal whip failed: This board is locked",
                AutoSubmissionMessages.forFailure("Abyssal whip", error));
    }
}
