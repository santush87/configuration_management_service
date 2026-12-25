package com.martin.aleksandrov.configuration_management_service.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import jakarta.persistence.Version;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(
        name = "config_entries",
        uniqueConstraints = @UniqueConstraint(
                name = "uk_config_entry_key",
                columnNames = {"application", "environment", "config_key"}
        ),
        indexes = {
                @Index(name = "idx_config_app_env_id", columnList = "application,environment,id"),
                @Index(name = "idx_config_application_id", columnList = "application,id"),
                @Index(name = "idx_config_key", columnList = "config_key"),
                @Index(name = "idx_config_environment_id", columnList = "environment,id")
        }
)
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class ConfigurationEntry {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "application", nullable = false, length = 100)
    private String application;

    @Column(name = "environment", nullable = false, length = 50)
    private String environment;

    @Column(name = "config_key", nullable = false, length = 150)
    private String configKey;

    @Column(name = "config_value", nullable = false, columnDefinition = "text")
    private String configValue;

    @Version
    @Column(nullable = false)
    private Long version;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    public ConfigurationEntry(String application, String environment, String configKey, String configValue) {
        update(application, environment, configKey, configValue);
    }

    public void update(String application, String environment, String configKey, String configValue) {
        this.application = application;
        this.environment = environment;
        this.configKey = configKey;
        this.configValue = configValue;
    }

    @PrePersist
    public void prePersist() {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        createdAt = now;
        updatedAt = now;
    }

    @PreUpdate
    public void preUpdate() {
        updatedAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
    }
}
