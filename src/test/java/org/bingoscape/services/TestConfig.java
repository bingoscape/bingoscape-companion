package org.bingoscape.services;

import org.bingoscape.BingoScapeConfig;

/** A config with a settable API key, base URL and developer override; everything else uses the defaults. */
class TestConfig implements BingoScapeConfig {
    String apiKey = "bsn_testkey";
    String apiBaseUrl = "https://bingoscape.org";
    boolean allowCustomServer;
    String accessToken = "";
    String refreshToken = "";

    @Override
    public String accessToken() {
        return accessToken;
    }

    @Override
    public void accessToken(String token) {
        accessToken = token;
    }

    @Override
    public String refreshToken() {
        return refreshToken;
    }

    @Override
    public void refreshToken(String token) {
        refreshToken = token;
    }

    @Override
    public String apiKey() {
        return apiKey;
    }

    @Override
    public void apiKey(String key) {
        apiKey = key;
    }

    @Override
    public String apiBaseUrl() {
        return apiBaseUrl;
    }

    @Override
    public boolean allowCustomServer() {
        return allowCustomServer;
    }

    @Override
    public void pinnedBingoId(String id) {
    }

    @Override
    public void pinnedTileIds(String ids) {
    }
}
