package org.bingoscape.ui;

import org.bingoscape.models.ApiError;
import org.bingoscape.models.DeviceCode;
import org.bingoscape.models.User;
import org.bingoscape.services.ApiResponses;

import java.util.Locale;

/**
 * What the side panel says about the connection to BingoScape: connected (and as whom), not connected, a
 * link in progress (with its code), a refused key or ended link, an untrusted server URL, or the server being
 * unreachable. Pure, so the texts can be tested without Swing.
 */
public final class ConnectionStatus {
    public enum State {
        NOT_CONFIGURED, CHECKING, LINKING, CONNECTED, KEY_REJECTED, UNTRUSTED_SERVER, UNREACHABLE, UPDATE_REQUIRED, ERROR
    }

    private final State state;
    private final String headline;
    private final String detail;
    private final User user;
    private final boolean linked;
    private final String linkCode;

    private ConnectionStatus(State state, String headline, String detail, User user) {
        this(state, headline, detail, user, false, null);
    }

    private ConnectionStatus(State state, String headline, String detail, User user, boolean linked, String linkCode) {
        this.state = state;
        this.headline = headline;
        this.detail = detail;
        this.user = user;
        this.linked = linked;
        this.linkCode = linkCode;
    }

    public static ConnectionStatus notConfigured() {
        return new ConnectionStatus(State.NOT_CONFIGURED, "Not connected",
                "Press 'Link account' to connect this RuneLite to your bingoscape.org account.",
                null);
    }

    public static ConnectionStatus checking() {
        return new ConnectionStatus(State.CHECKING, "Connecting...", "Checking your connection to BingoScape.", null);
    }

    /** A link is waiting for the player to approve {@code code} on the website. */
    public static ConnectionStatus linking(DeviceCode code) {
        String where = displayUrl(code.getVerificationUri());
        return new ConnectionStatus(State.LINKING, "Link code " + code.getUserCode(),
                "Your browser opens " + where + ". Sign in, check that it shows this code and approve. "
                        + "No browser? Go to " + where + " and enter the code.",
                null, false, code.getUserCode());
    }

    /** Connected with a legacy API key. */
    public static ConnectionStatus connected(User user) {
        return connected(user, false);
    }

    /** @param linked true when connected through a linked account (device tokens), false for an API key */
    public static ConnectionStatus connected(User user, boolean linked) {
        return new ConnectionStatus(State.CONNECTED, null, null, user, linked, null);
    }

    /** This plugin is older than the server's minimum version ({@code minVersion}, may be null). */
    public static ConnectionStatus updateRequired(String minVersion) {
        return new ConnectionStatus(State.UPDATE_REQUIRED, "Update required",
                ApiResponses.updateRequiredMessage(minVersion), null);
    }

    public static ConnectionStatus fromError(ApiError error) {
        String code = error.getCode();
        if (ApiError.CODE_UPDATE_REQUIRED.equals(code)) {
            return new ConnectionStatus(State.UPDATE_REQUIRED, "Update required", error.getMessage(), null);
        }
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
            if (ApiError.CODE_LINK_ENDED.equals(code)) {
                headline = "Link ended";
            } else if (ApiError.CODE_KEY_REVOKED.equals(code)) {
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
        return state != State.CONNECTED && state != State.CHECKING && state != State.LINKING;
    }

    /** The code to show while linking; null otherwise. */
    public String getLinkCode() {
        return linkCode;
    }

    /** Whether the panel offers "Link account": not connected, a refused key or ended link, or connected with a key. */
    public boolean canLink() {
        return state == State.NOT_CONFIGURED || state == State.KEY_REJECTED || (state == State.CONNECTED && !linked);
    }

    /** Whether the panel offers "Unlink": connected through a linked account. */
    public boolean canUnlink() {
        return state == State.CONNECTED && linked;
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
        if (state == State.LINKING) {
            return "Waiting for you to approve the link on bingoscape.org...";
        }
        return detail;
    }

    /**
     * A warning while connected with a legacy API key: keys are deprecated (they still work), linking replaces
     * them. Null when linked or not connected.
     */
    public String legacyKeyWarning() {
        if (state != State.CONNECTED || linked) {
            return null;
        }
        return "You are using a legacy API key. Press 'Link account' to link this RuneLite instead; "
                + "then revoke the key on bingoscape.org.";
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

    /** "bingoscape.org/link" for "https://bingoscape.org/link". */
    private static String displayUrl(String url) {
        if (isBlank(url)) {
            return "bingoscape.org/link";
        }
        return url.replaceFirst("^https?://", "");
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
