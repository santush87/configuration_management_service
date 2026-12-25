package com.martin.aleksandrov.configuration_management_service.service;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("app.outbox")
public record OutboxSettings(
        @DefaultValue("20") @Min(1) @Max(500) int batchSize,
        @DefaultValue("10") @Min(1) @Max(100) int maxAttempts,
        @DefaultValue("30") @Min(15) @Max(3600) int leaseSeconds,
        @DefaultValue("500") @Min(1) @Max(60000) int initialDelayMs,
        @DefaultValue("60000") @Min(1) @Max(3600000) int maxDelayMs,
        @DefaultValue("7") @Min(1) @Max(3650) int retentionDays
) {
    long retryDelay(int attempt) {
        return Math.min(maxDelayMs, (long) initialDelayMs << Math.min(30, attempt - 1));
    }
}
