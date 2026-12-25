package com.martin.aleksandrov.configuration_management_service.model;

import java.time.Instant;
import java.util.UUID;

public record ConfigurationEvent(
        Type eventType, Long id, String application, String environment,
        String configKey, Long version, Instant timestamp,
        UUID eventId, long eventSequence, int schemaVersion
) {
    public enum Type { CREATED, UPDATED, DELETED }
}
