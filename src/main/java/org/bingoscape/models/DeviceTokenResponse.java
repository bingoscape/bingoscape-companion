package org.bingoscape.models;

import lombok.Data;

/**
 * Answer of the device token and refresh endpoints: the tokens with the linked user, or (HTTP 400) an
 * {@code error} such as authorization_pending, slow_down, expired_token, access_denied or invalid_grant.
 */
@Data
public class DeviceTokenResponse {
    private String accessToken;
    private String refreshToken;
    private long expiresIn;
    private User user;
    private String error;
    /** With slow_down: the interval to use from now on. */
    private int interval;
}
