package com.martin.aleksandrov.configuration_management_service.repository;

import com.martin.aleksandrov.configuration_management_service.model.ConfigurationEntry;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ConfigurationEntryRepository extends JpaRepository<ConfigurationEntry, Long> {
    Optional<ConfigurationEntry> findByApplicationAndEnvironmentAndConfigKey(
            String application,
            String environment,
            String configKey
    );

    boolean existsByApplicationAndEnvironmentAndConfigKey(
            String application,
            String environment,
            String configKey
    );

    List<ConfigurationEntry> findAllByApplication(String application);

    List<ConfigurationEntry> findAllByApplicationAndEnvironment(String application, String environment);
}
