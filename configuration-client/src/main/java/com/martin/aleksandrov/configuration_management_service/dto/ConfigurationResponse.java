package com.martin.aleksandrov.configuration_management_service.dto;

import java.io.Serial;
import java.io.Serializable;
import java.time.Instant;
import lombok.Builder;

@Builder
public record ConfigurationResponse(
        Long id, String application, String environment, String configKey,
        String configValue, Long version, Instant createdAt, Instant updatedAt
) implements Serializable {
    @Serial
    private static final long serialVersionUID = 1L;

    // Keep the original Java client accessors during the transition to records.
    public Long getId() { return id; }
    public String getApplication() { return application; }
    public String getEnvironment() { return environment; }
    public String getConfigKey() { return configKey; }
    public String getConfigValue() { return configValue; }
    public Long getVersion() { return version; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }

    @Override
    public String toString() {
        return "ConfigurationResponse[id=" + id + ", version=" + version + "]";
    }
}
