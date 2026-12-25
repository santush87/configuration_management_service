package com.martin.aleksandrov.configuration_management_service.client;

public final class ConfigurationTransportException extends ConfigurationClientException {
    ConfigurationTransportException() {
        super("Configuration service request failed or returned an unreadable response");
    }
}
