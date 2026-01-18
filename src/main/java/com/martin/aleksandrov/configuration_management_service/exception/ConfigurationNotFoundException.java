package com.martin.aleksandrov.configuration_management_service.exception;

public class ConfigurationNotFoundException extends RuntimeException {
    public ConfigurationNotFoundException(Long id) {
        super("Configuration not found: " + id);
    }

    public ConfigurationNotFoundException(String application, String environment, String configKey) {
        super("Configuration not found: " + application + "/" + environment + "/" + configKey);
    }
}
