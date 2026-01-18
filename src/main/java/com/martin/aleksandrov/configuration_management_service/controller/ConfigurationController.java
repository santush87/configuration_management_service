package com.martin.aleksandrov.configuration_management_service.controller;

import com.martin.aleksandrov.configuration_management_service.dto.ConfigurationRequest;
import com.martin.aleksandrov.configuration_management_service.dto.ConfigurationResponse;
import com.martin.aleksandrov.configuration_management_service.service.ConfigurationService;
import jakarta.validation.Valid;
import java.util.List;
import java.util.Optional;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/configurations")
public class ConfigurationController {

    private final ConfigurationService service;

    public ConfigurationController(ConfigurationService service) {
        this.service = service;
    }

    @PostMapping
    public ResponseEntity<ConfigurationResponse> create(@Valid @RequestBody ConfigurationRequest request) {
        ConfigurationResponse response = service.create(request);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @GetMapping("/{id}")
    public ConfigurationResponse getById(@PathVariable Long id) {
        return service.getById(id);
    }

    @GetMapping
    public List<ConfigurationResponse> list(
            @RequestParam Optional<String> application,
            @RequestParam Optional<String> environment
    ) {
        return service.list(application, environment);
    }

    @GetMapping("/lookup")
    public ConfigurationResponse lookup(
            @RequestParam String application,
            @RequestParam String environment,
            @RequestParam String key
    ) {
        return service.getByKey(application, environment, key);
    }

    @PutMapping("/{id}")
    public ConfigurationResponse update(@PathVariable Long id, @Valid @RequestBody ConfigurationRequest request) {
        return service.update(id, request);
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable Long id) {
        service.delete(id);
        return ResponseEntity.noContent().build();
    }
}
