package org.bingoscape.models;

import lombok.Data;

/** The JSON body of an error answer: {@code { error, code }} (code since server API 3.1). */
@Data
public class ErrorResponse {
    private String error;
    private String code;
    /** With code plugin_update_required: the oldest plugin version the server accepts. */
    private String minPluginVersion;
}
