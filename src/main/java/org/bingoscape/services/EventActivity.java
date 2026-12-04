package org.bingoscape.services;

import org.bingoscape.models.EventData;

import java.util.Date;
import java.util.List;

/** Whether the team feed is worth following closely: one of the player's events is (about to be) running. */
public final class EventActivity {
    /** An event starting this soon already counts. */
    static final long LEAD_MS = 3_600_000L;

    private EventActivity() {
    }

    /** True when the player is on a team of an event that runs now or starts within the hour. */
    public static boolean hasActiveEvent(List<EventData> events, Date now) {
        if (events == null) {
            return false;
        }
        for (EventData event : events) {
            if (event == null || event.getUserTeam() == null) {
                continue;
            }
            boolean started = event.getStartDate() == null || event.getStartDate().getTime() <= now.getTime() + LEAD_MS;
            boolean ended = event.getEndDate() != null && event.getEndDate().getTime() < now.getTime();
            if (started && !ended) {
                return true;
            }
        }
        return false;
    }
}
