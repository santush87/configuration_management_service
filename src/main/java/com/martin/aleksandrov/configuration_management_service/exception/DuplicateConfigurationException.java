package com.martin.aleksandrov.configuration_management_service.exception;

public class DuplicateConfigurationException extends RuntimeException {
    public DuplicateConfigurationException(String application, String environment, String configKey) {
        super("Configuration already exists: " + application + "/" + environment + "/" + configKey);
    }
}
