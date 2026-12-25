package com.martin.aleksandrov.configuration_management_service.client;

import org.springframework.web.client.RestClientException;

public class ConfigurationClientException extends RestClientException {
    private final int status;

    public ConfigurationClientException(int status) {
        super("Configuration service returned HTTP " + status);
        this.status = status;
    }

    protected ConfigurationClientException(String message) {
        super(message);
        this.status = 0;
    }

    /** Returns zero when no HTTP error status is available. */
    public int status() {
        return status;
    }
}
