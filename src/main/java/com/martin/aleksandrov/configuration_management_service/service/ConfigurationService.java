package com.martin.aleksandrov.configuration_management_service.service;

import com.martin.aleksandrov.configuration_management_service.dto.ConfigurationRequest;
import com.martin.aleksandrov.configuration_management_service.dto.ConfigurationResponse;
import com.martin.aleksandrov.configuration_management_service.exception.ConfigurationNotFoundException;
import com.martin.aleksandrov.configuration_management_service.exception.DuplicateConfigurationException;
import com.martin.aleksandrov.configuration_management_service.model.ConfigurationEntry;
import com.martin.aleksandrov.configuration_management_service.model.ConfigurationEvent;
import com.martin.aleksandrov.configuration_management_service.repository.ConfigurationEntryRepository;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ConfigurationService {

    private static final String CACHE_NAME = "configLookup";

    private final ConfigurationEntryRepository repository;
    private final ConfigurationPublisher publisher;
    private final CacheManager cacheManager;

    public ConfigurationService(
            ConfigurationEntryRepository repository,
            ConfigurationPublisher publisher,
            CacheManager cacheManager
    ) {
        this.repository = repository;
        this.publisher = publisher;
        this.cacheManager = cacheManager;
    }

    @Transactional
    public ConfigurationResponse create(ConfigurationRequest request) {
        if (repository.existsByApplicationAndEnvironmentAndConfigKey(
                request.getApplication(),
                request.getEnvironment(),
                request.getConfigKey()
        )) {
            throw new DuplicateConfigurationException(
                    request.getApplication(),
                    request.getEnvironment(),
                    request.getConfigKey()
            );
        }

        ConfigurationEntry entry = ConfigurationEntry.builder()
                .application(request.getApplication())
                .environment(request.getEnvironment())
                .configKey(request.getConfigKey())
                .configValue(request.getConfigValue())
                .build();

        ConfigurationEntry saved = repository.save(entry);
        evictLookupCache(saved);
        publishEvent("CREATED", saved);
        return toResponse(saved);
    }

    @Transactional(readOnly = true)
    public ConfigurationResponse getById(Long id) {
        ConfigurationEntry entry = repository.findById(id)
                .orElseThrow(() -> new ConfigurationNotFoundException(id));
        return toResponse(entry);
    }

    @Transactional(readOnly = true)
    public List<ConfigurationResponse> list(Optional<String> application, Optional<String> environment) {
        List<ConfigurationEntry> entries;
        if (application.isPresent() && environment.isPresent()) {
            entries = repository.findAllByApplicationAndEnvironment(application.get(), environment.get());
        } else if (application.isPresent()) {
            entries = repository.findAllByApplication(application.get());
        } else {
            entries = repository.findAll();
        }
        return entries.stream().map(this::toResponse).toList();
    }

    @Cacheable(cacheNames = CACHE_NAME, key = "#p0 + ':' + #p1 + ':' + #p2")
    @Transactional(readOnly = true)
    public ConfigurationResponse getByKey(String application, String environment, String configKey) {
        ConfigurationEntry entry = repository.findByApplicationAndEnvironmentAndConfigKey(
                        application,
                        environment,
                        configKey
                )
                .orElseThrow(() -> new ConfigurationNotFoundException(application, environment, configKey));
        return toResponse(entry);
    }

    @Transactional
    public ConfigurationResponse update(Long id, ConfigurationRequest request) {
        ConfigurationEntry entry = repository.findById(id)
                .orElseThrow(() -> new ConfigurationNotFoundException(id));

        boolean keyChanged = !entry.getApplication().equals(request.getApplication())
                || !entry.getEnvironment().equals(request.getEnvironment())
                || !entry.getConfigKey().equals(request.getConfigKey());

        if (keyChanged && repository.existsByApplicationAndEnvironmentAndConfigKey(
                request.getApplication(),
                request.getEnvironment(),
                request.getConfigKey()
        )) {
            throw new DuplicateConfigurationException(
                    request.getApplication(),
                    request.getEnvironment(),
                    request.getConfigKey()
            );
        }

        entry.setApplication(request.getApplication());
        entry.setEnvironment(request.getEnvironment());
        entry.setConfigKey(request.getConfigKey());
        entry.setConfigValue(request.getConfigValue());

        ConfigurationEntry saved = repository.save(entry);
        evictLookupCache(saved);
        publishEvent("UPDATED", saved);
        return toResponse(saved);
    }

    @Transactional
    public void delete(Long id) {
        ConfigurationEntry entry = repository.findById(id)
                .orElseThrow(() -> new ConfigurationNotFoundException(id));
        repository.delete(entry);
        evictLookupCache(entry);
        publishEvent("DELETED", entry);
    }

    private void publishEvent(String type, ConfigurationEntry entry) {
        ConfigurationEvent event = ConfigurationEvent.builder()
                .eventType(type)
                .id(entry.getId())
                .application(entry.getApplication())
                .environment(entry.getEnvironment())
                .configKey(entry.getConfigKey())
                .version(entry.getVersion())
                .timestamp(Instant.now())
                .build();
        publisher.publish(event);
    }

    private void evictLookupCache(ConfigurationEntry entry) {
        Cache cache = cacheManager.getCache(CACHE_NAME);
        if (cache != null) {
            String key = entry.getApplication() + ":" + entry.getEnvironment() + ":" + entry.getConfigKey();
            cache.evict(key);
        }
    }

    private ConfigurationResponse toResponse(ConfigurationEntry entry) {
        return ConfigurationResponse.builder()
                .id(entry.getId())
                .application(entry.getApplication())
                .environment(entry.getEnvironment())
                .configKey(entry.getConfigKey())
                .configValue(entry.getConfigValue())
                .version(entry.getVersion())
                .createdAt(entry.getCreatedAt())
                .updatedAt(entry.getUpdatedAt())
                .build();
    }
}
