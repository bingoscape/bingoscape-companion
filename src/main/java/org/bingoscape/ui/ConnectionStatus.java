package org.bingoscape.ui;

import org.bingoscape.models.ApiError;
import org.bingoscape.models.User;

import java.util.Locale;

/**
 * What the side panel says about the connection to BingoScape: connected (and as whom), no key, a refused
 * key (unknown, revoked, expired), an untrusted server URL, or the server being unreachable. Pure, so the
 * texts can be tested without Swing.
 */
public final class ConnectionStatus {
    public enum State {
        NOT_CONFIGURED, CHECKING, CONNECTED, KEY_REJECTED, UNTRUSTED_SERVER, UNREACHABLE, ERROR
    }

    private final State state;
    private final String headline;
    private final String detail;
    private final User user;

    private ConnectionStatus(State state, String headline, String detail, User user) {
        this.state = state;
        this.headline = headline;
        this.detail = detail;
        this.user = user;
    }

    public static ConnectionStatus notConfigured() {
        return new ConnectionStatus(State.NOT_CONFIGURED, "Not connected",
                "Create an API key on bingoscape.org (Profile > RuneLite) and paste it in the plugin settings under Connection > API Key.",
                null);
    }

    public static ConnectionStatus checking() {
        return new ConnectionStatus(State.CHECKING, "Connecting...", "Checking your API key.", null);
    }

    public static ConnectionStatus connected(User user) {
        return new ConnectionStatus(State.CONNECTED, null, null, user);
    }

    public static ConnectionStatus fromError(ApiError error) {
        String code = error.getCode();
        if (ApiError.CODE_KEY_MISSING.equals(code)) {
            return notConfigured();
        }
        if (ApiError.CODE_UNTRUSTED_SERVER.equals(code)) {
            return new ConnectionStatus(State.UNTRUSTED_SERVER, "Server URL not trusted", error.getMessage(), null);
        }
        if (ApiError.CODE_NETWORK.equals(code)) {
            return new ConnectionStatus(State.UNREACHABLE, "BingoScape unreachable", error.getMessage(), null);
        }
        if (error.isKeyRejected()) {
            String headline;
            if (ApiError.CODE_KEY_REVOKED.equals(code)) {
                headline = "API key revoked";
            } else if (ApiError.CODE_KEY_EXPIRED.equals(code)) {
                headline = "API key expired";
            } else {
                headline = "API key not recognised";
            }
            return new ConnectionStatus(State.KEY_REJECTED, headline, error.getMessage(), null);
        }
        return new ConnectionStatus(State.ERROR, "Connection problem", error.getMessage(), null);
    }

    public State getState() {
        return state;
    }

    public User getUser() {
        return user;
    }

    public boolean isProblem() {
        return state != State.CONNECTED && state != State.CHECKING;
    }

    /**
     * The status line. Connected reads "Connected as {name} (RSN {rsn}) · Team {team}", leaving out the parts
     * that are unknown.
     */
    public String headline(String teamName) {
        if (state != State.CONNECTED) {
            return headline;
        }
        StringBuilder text = new StringBuilder("Connected as ").append(displayName());
        String rsn = user == null ? null : user.getRunescapeName();
        if (!isBlank(rsn)) {
            text.append(" (RSN ").append(rsn).append(')');
        }
        if (!isBlank(teamName)) {
            text.append(" · Team ").append(teamName);
        }
        return text.toString();
    }

    /** What to do about a problem; null when connected. */
    public String detail() {
        return detail;
    }

    /** What the panel shows instead of the event list when it is empty. */
    public String emptyEventsMessage() {
        if (state == State.CONNECTED) {
            return "You're not in any active event with a visible board. Join one on bingoscape.org, then press reload.";
        }
        if (state == State.CHECKING) {
            return "Loading events...";
        }
        return detail;
    }

    /**
     * A warning when the logged-in game account is not the RSN on the BingoScape profile: the server then
     * leaves auto-submitted drops for review. Null when they match or when either is unknown.
     */
    public String accountWarning(String gameAccountName) {
        if (state != State.CONNECTED || isBlank(gameAccountName)) {
            return null;
        }
        String rsn = user == null ? null : user.getRunescapeName();
        if (isBlank(rsn)) {
            return "Set your RSN on your bingoscape.org profile, or drops you auto-submit need a manual review.";
        }
        if (!normalize(rsn).equals(normalize(gameAccountName))) {
            return "You are logged in as " + gameAccountName + ", but your BingoScape RSN is " + rsn
                    + ". Drops you auto-submit need a manual review.";
        }
        return null;
    }

    private String displayName() {
        if (user == null) {
            return "?";
        }
        return !isBlank(user.getName()) ? user.getName() : String.valueOf(user.getRunescapeName());
    }

    /** Case, spaces, underscores and hyphens are ignored, like the game and the server do. */
    static String normalize(String name) {
        return name.toLowerCase(Locale.ROOT).replaceAll("[\\s\\u00a0_-]+", " ").trim();
    }

    private static boolean isBlank(String text) {
        return text == null || text.trim().isEmpty();
    }
}
