package org.bingoscape.services;

import org.bingoscape.models.EventData;
import org.bingoscape.models.UserTeam;
import org.junit.Test;

import java.util.Date;
import java.util.List;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** Whether any of the player's events is running, so the team feed is worth following closely. */
public class EventActivityTest {
    private static final long HOUR = 3_600_000L;
    private static final Date NOW = new Date(1_800_000_000_000L);

    private static EventData event(long startOffset, long endOffset, boolean team) {
        EventData event = new EventData();
        event.setStartDate(new Date(NOW.getTime() + startOffset));
        event.setEndDate(new Date(NOW.getTime() + endOffset));
        event.setUserTeam(team ? new UserTeam() : null);
        return event;
    }

    @Test
    public void aRunningEventWithATeamIsActive() {
        assertTrue(EventActivity.hasActiveEvent(List.of(event(-HOUR, HOUR, true)), NOW));
    }

    @Test
    public void anEventStartingWithinTheHourCountsAlready() {
        assertTrue(EventActivity.hasActiveEvent(List.of(event(HOUR / 2, 5 * HOUR, true)), NOW));
        assertFalse(EventActivity.hasActiveEvent(List.of(event(2 * HOUR, 5 * HOUR, true)), NOW));
    }

    @Test
    public void endedEventsAndEventsWithoutATeamAreNot() {
        assertFalse(EventActivity.hasActiveEvent(List.of(event(-5 * HOUR, -HOUR, true)), NOW));
        assertFalse(EventActivity.hasActiveEvent(List.of(event(-HOUR, HOUR, false)), NOW));
        assertFalse(EventActivity.hasActiveEvent(List.of(), NOW));
    }

    @Test
    public void missingDatesDoNotRuleAnEventOut() {
        EventData open = new EventData();
        open.setUserTeam(new UserTeam());
        assertTrue(EventActivity.hasActiveEvent(List.of(open), NOW));
    }
}
