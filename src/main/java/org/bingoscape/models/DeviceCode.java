package org.bingoscape.models;

import lombok.Data;

/** Answer of {@code POST /api/runelite/v1/device/code}: the code to show and how to poll for the link. */
@Data
public class DeviceCode {
    /** Secret; only sent back to the token endpoint. */
    private String deviceCode;
    /** What the player types on the website, like K7Q-4MX. */
    private String userCode;
    private String verificationUri;
    /** The verification page with the code filled in. */
    private String verificationUriComplete;
    /** Seconds until the code expires. */
    private int expiresIn;
    /** Seconds to wait between polls. */
    private int interval;
}
