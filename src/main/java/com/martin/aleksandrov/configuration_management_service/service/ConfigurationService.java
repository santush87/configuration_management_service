package com.martin.aleksandrov.configuration_management_service.service;

import com.martin.aleksandrov.configuration_management_service.dto.ConfigurationPage;
import com.martin.aleksandrov.configuration_management_service.dto.ConfigurationRequest;
import com.martin.aleksandrov.configuration_management_service.dto.ConfigurationResponse;
import com.martin.aleksandrov.configuration_management_service.exception.ConfigurationNotFoundException;
import com.martin.aleksandrov.configuration_management_service.exception.DuplicateConfigurationException;
import com.martin.aleksandrov.configuration_management_service.exception.PreconditionFailedException;
import com.martin.aleksandrov.configuration_management_service.model.ConfigurationEntry;
import com.martin.aleksandrov.configuration_management_service.model.ConfigurationEvent.Type;
import com.martin.aleksandrov.configuration_management_service.repository.ConfigurationEntryRepository;
import jakarta.persistence.criteria.Predicate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ConfigurationService {
    private final ConfigurationEntryRepository repository;
    private final LookupCache cache;
    private final Outbox outbox;
    private final ApplicationEventPublisher events;

    public ConfigurationService(ConfigurationEntryRepository repository, LookupCache cache,
                                ApplicationEventPublisher events, Outbox outbox) {
        this.repository = repository;
        this.cache = cache;
        this.events = events;
        this.outbox = outbox;
    }

    @Transactional
    public ConfigurationResponse create(ConfigurationRequest request) {
        var entry = new ConfigurationEntry(request.application(), request.environment(),
                request.configKey(), request.configValue());
        return save(entry, Type.CREATED, LookupKey.of(entry));
    }

    @Transactional(readOnly = true)
    public ConfigurationResponse getById(Long id) {
        return response(find(id));
    }

    @Transactional(readOnly = true)
    public List<ConfigurationResponse> list(Optional<String> application, Optional<String> environment) {
        List<ConfigurationEntry> entries;
        if (application.isPresent() && environment.isPresent()) {
            entries = repository.findAllByApplicationAndEnvironment(application.get(), environment.get());
        } else if (application.isPresent()) {
            entries = repository.findAllByApplication(application.get());
        } else if (environment.isPresent()) {
            entries = repository.findAllByEnvironment(environment.get());
        } else {
            entries = repository.findAll();
        }
        return entries.stream().map(ConfigurationService::response).toList();
    }

    @Transactional(readOnly = true)
    public ConfigurationPage page(String application, String environment, String configKey,
                                  int page, int size, String sort, String direction) {
        var order = Sort.by(Sort.Direction.fromString(direction), sort);
        if (!sort.equals("id")) order = order.and(Sort.by("id"));
        Specification<ConfigurationEntry> filter = (root, query, cb) -> {
            var criteria = new ArrayList<Predicate>();
            if (application != null) criteria.add(cb.equal(root.get("application"), application));
            if (environment != null) criteria.add(cb.equal(root.get("environment"), environment));
            if (configKey != null) criteria.add(cb.equal(root.get("configKey"), configKey));
            return cb.and(criteria.toArray(Predicate[]::new));
        };
        var result = repository.findAll(filter, PageRequest.of(page, size, order)).map(ConfigurationService::response);
        return new ConfigurationPage(result.getContent(), page, size, result.getTotalElements(),
                result.getTotalPages(), result.isFirst(), result.isLast());
    }

    public ConfigurationResponse getByKey(String application, String environment, String configKey) {
        var key = new LookupKey(application, environment, configKey);
        return cache.lookup(key, () -> repository
                .findByApplicationAndEnvironmentAndConfigKey(application, environment, configKey)
                .map(ConfigurationService::response)
                .orElseThrow(() -> new ConfigurationNotFoundException(application, environment, configKey)));
    }

    @Transactional
    public ConfigurationResponse update(Long id, ConfigurationRequest request) {
        return update(id, request, null);
    }

    @Transactional
    public ConfigurationResponse update(Long id, ConfigurationRequest request, String ifMatch) {
        var entry = forChange(id, ifMatch);
        var oldKey = LookupKey.of(entry);
        if (oldKey.equals(new LookupKey(request.application(), request.environment(), request.configKey()))
                && entry.getConfigValue().equals(request.configValue())) {
            return response(entry);
        }
        entry.update(request.application(), request.environment(), request.configKey(), request.configValue());
        return save(entry, Type.UPDATED, oldKey);
    }

    @Transactional
    public void delete(Long id) {
        delete(id, null);
    }

    @Transactional
    public void delete(Long id, String ifMatch) {
        var entry = forChange(id, ifMatch);
        repository.delete(entry);
        repository.flush();
        notifyChange(entry, Type.DELETED, LookupKey.of(entry));
    }

    private ConfigurationEntry forChange(Long id, String ifMatch) {
        if (ifMatch == null) return find(id);
        var entry = repository.findById(id).orElseThrow(PreconditionFailedException::new);
        ConfigurationTag.requireMatch(ifMatch, id, entry.getVersion());
        return entry;
    }

    private ConfigurationEntry find(Long id) {
        return repository.findById(id).orElseThrow(() -> new ConfigurationNotFoundException(id));
    }

    private ConfigurationResponse save(ConfigurationEntry entry, Type type, LookupKey previous) {
        try {
            // Flush before taking a snapshot of the optimistic version and audit timestamps.
            entry = repository.saveAndFlush(entry);
        } catch (DataIntegrityViolationException failure) {
            if (failure.getCause() instanceof ConstraintViolationException violation
                    && "uk_config_entry_key".equals(violation.getConstraintName())) {
                throw new DuplicateConfigurationException(entry.getApplication(), entry.getEnvironment(),
                        entry.getConfigKey());
            }
            throw failure;
        }
        notifyChange(entry, type, previous);
        return response(entry);
    }

    private void notifyChange(ConfigurationEntry entry, Type type, LookupKey previous) {
        outbox.append(entry, type);
        events.publishEvent(new ConfigurationChanged(previous, LookupKey.of(entry)));
    }

    private static ConfigurationResponse response(ConfigurationEntry entry) {
        return new ConfigurationResponse(entry.getId(), entry.getApplication(), entry.getEnvironment(),
                entry.getConfigKey(), entry.getConfigValue(), entry.getVersion(),
                entry.getCreatedAt(), entry.getUpdatedAt());
    }
}
