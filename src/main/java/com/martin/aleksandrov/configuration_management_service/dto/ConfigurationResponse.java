package com.martin.aleksandrov.configuration_management_service.dto;

import java.io.Serial;
import java.io.Serializable;
import java.time.Instant;
import lombok.Builder;
import lombok.Value;

@Value
@Builder
public class ConfigurationResponse implements Serializable {
    @Serial
    private static final long serialVersionUID = 1L;

    Long id;
    String application;
    String environment;
    String configKey;
    String configValue;
    Long version;
    Instant createdAt;
    Instant updatedAt;
}
