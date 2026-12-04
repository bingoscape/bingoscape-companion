package org.bingoscape.models;

import lombok.Getter;

/** What the plugin tells the server when it starts linking: shown on the approval page. */
@Getter
public class DeviceCodeRequest {
    private final String deviceName;
    private final String rsn;
    private final String accountHash;

    /**
     * @param rsn         the logged-in account name, may be null; RuneLite's non-breaking spaces become spaces
     * @param accountHash the account hash as text, may be null
     */
    public DeviceCodeRequest(String deviceName, String rsn, String accountHash) {
        this.deviceName = deviceName;
        this.rsn = rsn == null ? null : rsn.replace(' ', ' ');
        this.accountHash = accountHash;
    }
}
