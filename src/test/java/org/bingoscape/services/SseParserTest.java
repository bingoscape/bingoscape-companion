package org.bingoscape.services;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** Server-Sent Events framing as the /v1/stream endpoint writes it. */
public class SseParserTest {
    private final List<SseParser.Event> events = new ArrayList<>();
    private final SseParser parser = new SseParser(events::add);

    private void feed(String text) {
        for (String line : text.split("\n", -1)) {
            parser.line(line);
        }
    }

    @Test
    public void readsIdEventAndData() {
        feed("id: c1\nevent: ready\ndata: {\"resync\":false}\n\n");

        assertEquals(1, events.size());
        assertEquals("c1", events.get(0).getId());
        assertEquals("ready", events.get(0).getName());
        assertEquals("{\"resync\":false}", events.get(0).getData());
    }

    @Test
    public void skipsCommentsAndRetryHints() {
        feed("retry: 5000\n\n: heartbeat\n\nevent: board\ndata: {\"bingoId\":\"b\"}\n\n");

        assertEquals(1, events.size());
        assertEquals("board", events.get(0).getName());
        assertNull(events.get(0).getId());
    }

    @Test
    public void joinsMultiLineDataAndDefaultsTheName() {
        feed("data: a\ndata: b\n\n");

        assertEquals("message", events.get(0).getName());
        assertEquals("a\nb", events.get(0).getData());
    }

    @Test
    public void remembersTheLastIdForReconnects() {
        feed("id: c1\nevent: ready\ndata: {}\n\nevent: board\ndata: {}\n\nid: c2\nevent: feed\ndata: {}\n\n");

        assertEquals("c2", parser.getLastEventId());
        assertEquals(3, events.size());
    }

    @Test
    public void acceptsFieldsWithoutTheSpaceAndCarriageReturns() {
        feed("event:feed\r\ndata:{}\r\n\r\n");

        assertEquals(1, events.size());
        assertEquals("feed", events.get(0).getName());
        assertEquals("{}", events.get(0).getData());
    }

    @Test
    public void ignoresAnEventWithoutData() {
        feed("event: nothing\n\n");

        assertTrue(events.isEmpty());
    }
}
