package com.martin.aleksandrov.configuration_management_service.model;

import java.time.Instant;
import lombok.Builder;
import lombok.Value;

@Value
@Builder
public class ConfigurationEvent {
    String eventType;
    Long id;
    String application;
    String environment;
    String configKey;
    Long version;
    Instant timestamp;
}
