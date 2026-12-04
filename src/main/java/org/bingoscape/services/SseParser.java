package org.bingoscape.services;

import lombok.Value;

import java.util.function.Consumer;

/**
 * Splits a Server-Sent Events stream (fed line by line) into events, as the
 * BingoScape {@code /api/runelite/v1/stream} endpoint writes them. Comments and
 * {@code retry:} hints are skipped; an event without data is dropped. Not thread-safe:
 * one parser per connection.
 */
final class SseParser {
    @Value
    static class Event {
        /** The {@code id:} of the event, or null when it had none. */
        String id;
        /** The {@code event:} name, "message" when it had none. */
        String name;
        String data;
    }

    private final Consumer<Event> onEvent;
    private String id;
    private String name;
    private StringBuilder data;
    private String lastEventId;

    SseParser(Consumer<Event> onEvent) {
        this.onEvent = onEvent;
    }

    /** The id of the last event that had one: send it as Last-Event-ID when reconnecting. */
    String getLastEventId() {
        return lastEventId;
    }

    void line(String raw) {
        String line = raw.endsWith("\r") ? raw.substring(0, raw.length() - 1) : raw;
        if (line.isEmpty()) {
            dispatch();
            return;
        }
        if (line.startsWith(":")) {
            return;
        }
        int colon = line.indexOf(':');
        String field = colon < 0 ? line : line.substring(0, colon);
        String value = colon < 0 ? "" : line.substring(colon + 1);
        if (value.startsWith(" ")) {
            value = value.substring(1);
        }
        switch (field) {
            case "id":
                id = value;
                break;
            case "event":
                name = value;
                break;
            case "data":
                if (data == null) {
                    data = new StringBuilder(value);
                } else {
                    data.append('\n').append(value);
                }
                break;
            default:
                // retry and unknown fields
                break;
        }
    }

    private void dispatch() {
        if (id != null) {
            lastEventId = id;
        }
        if (data != null) {
            onEvent.accept(new Event(id, name == null ? "message" : name, data.toString()));
        }
        id = null;
        name = null;
        data = null;
    }
}
