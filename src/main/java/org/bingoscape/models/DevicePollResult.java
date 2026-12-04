package org.bingoscape.models;

/** The outcome of one poll of the device token endpoint while the player approves the link. */
public final class DevicePollResult {
    public enum Status {
        /** Not approved yet; poll again after the interval. */
        PENDING,
        /** Polled too fast; poll again after {@link #getInterval()} seconds. */
        SLOW_DOWN,
        /** Approved: the tokens are stored and {@link #getUser()} is who the plugin is linked as. */
        LINKED,
        /** The code expired (or is unknown); start again. */
        EXPIRED,
        /** The player denied the link on the website. */
        DENIED,
        /** Network or server problem; poll again after the interval. */
        ERROR
    }

    private final Status status;
    private final int interval;
    private final User user;
    private final ApiError error;

    private DevicePollResult(Status status, int interval, User user, ApiError error) {
        this.status = status;
        this.interval = interval;
        this.user = user;
        this.error = error;
    }

    public static DevicePollResult of(Status status) {
        return new DevicePollResult(status, 0, null, null);
    }

    public static DevicePollResult slowDown(int interval) {
        return new DevicePollResult(Status.SLOW_DOWN, interval, null, null);
    }

    public static DevicePollResult linked(User user) {
        return new DevicePollResult(Status.LINKED, 0, user, null);
    }

    public static DevicePollResult error(ApiError error) {
        return new DevicePollResult(Status.ERROR, 0, null, error);
    }

    public Status getStatus() {
        return status;
    }

    public int getInterval() {
        return interval;
    }

    public User getUser() {
        return user;
    }

    public ApiError getError() {
        return error;
    }
}
