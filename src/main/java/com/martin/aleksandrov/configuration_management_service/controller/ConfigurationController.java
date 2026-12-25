package com.martin.aleksandrov.configuration_management_service.controller;

import com.martin.aleksandrov.configuration_management_service.dto.ConfigurationPage;
import com.martin.aleksandrov.configuration_management_service.dto.ConfigurationRequest;
import com.martin.aleksandrov.configuration_management_service.dto.ConfigurationResponse;
import com.martin.aleksandrov.configuration_management_service.service.ConfigurationService;
import com.martin.aleksandrov.configuration_management_service.service.ConfigurationTag;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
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
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/configurations")
@Tag(name = "Configurations")
public class ConfigurationController {
    private static final String IDENTIFIER = "(?s)(?!.*\\x00).*\\S.*";
    private final ConfigurationService service;

    public ConfigurationController(ConfigurationService service) {
        this.service = service;
    }

    @ApiResponse(responseCode = "201", description = "Configuration created", useReturnTypeSchema = true,
            headers = @Header(name = "ETag", description = "Strong configuration validator",
                    schema = @Schema(type = "string")))
    @PostMapping
    @Operation(summary = "Create a configuration with a unique application, environment and key")
    public ResponseEntity<ConfigurationResponse> create(@Valid @RequestBody ConfigurationRequest request) {
        return tagged(service.create(request), HttpStatus.CREATED);
    }

    @ApiResponse(responseCode = "200", description = "Current configuration", useReturnTypeSchema = true,
            headers = @Header(name = "ETag", description = "Strong configuration validator",
                    schema = @Schema(type = "string")))
    @Parameter(name = "If-None-Match", in = ParameterIn.HEADER, description = "Previously returned ETag")
    @ApiResponse(responseCode = "304", description = "Representation unchanged", content = @Content)
    @GetMapping("/{id}")
    @Operation(summary = "Read a configuration with a strong ETag. Matching If-None-Match returns 304")
    public ResponseEntity<ConfigurationResponse> getById(@PathVariable @Positive Long id) {
        return tagged(service.getById(id), HttpStatus.OK);
    }

    @GetMapping
    @Operation(summary = "Filter by application, environment, both or neither")
    public List<ConfigurationResponse> list(
            @RequestParam(required = false) @Pattern(regexp = IDENTIFIER) @Size(max = 100) String application,
            @RequestParam(required = false) @Pattern(regexp = IDENTIFIER) @Size(max = 50) String environment) {
        return service.list(Optional.ofNullable(application), Optional.ofNullable(environment));
    }

    @GetMapping("/page")
    @Operation(summary = "Page exact matches using a zero-based page and stable ordering")
    public ConfigurationPage page(
            @RequestParam(required = false) @Pattern(regexp = IDENTIFIER) @Size(max = 100) String application,
            @RequestParam(required = false) @Pattern(regexp = IDENTIFIER) @Size(max = 50) String environment,
            @RequestParam(required = false) @Pattern(regexp = IDENTIFIER) @Size(max = 150) String configKey,
            @RequestParam(defaultValue = "0") @Min(0) @Max(21474836) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size,
            @RequestParam(defaultValue = "id")
            @Pattern(regexp = "id|application|environment|configKey|version|createdAt|updatedAt") String sort,
            @RequestParam(defaultValue = "asc") @Pattern(regexp = "(?i)asc|desc") String direction) {
        return service.page(application, environment, configKey, page, size, sort, direction);
    }

    @ApiResponse(responseCode = "200", description = "Lookup result", useReturnTypeSchema = true,
            headers = @Header(name = "ETag", description = "Strong configuration validator",
                    schema = @Schema(type = "string")))
    @Parameter(name = "If-None-Match", in = ParameterIn.HEADER, description = "Previously returned ETag")
    @ApiResponse(responseCode = "304", description = "Representation unchanged", content = @Content)
    @GetMapping("/lookup")
    @Operation(summary = "Look up a configuration by its exact, case-sensitive identity")
    public ResponseEntity<ConfigurationResponse> lookup(
            @RequestParam @Pattern(regexp = IDENTIFIER) @Size(max = 100) String application,
            @RequestParam @Pattern(regexp = IDENTIFIER) @Size(max = 50) String environment,
            @RequestParam @Pattern(regexp = IDENTIFIER) @Size(max = 150) String key) {
        return tagged(service.getByKey(application, environment, key), HttpStatus.OK);
    }

    @ApiResponse(responseCode = "200", description = "Updated configuration", useReturnTypeSchema = true,
            headers = @Header(name = "ETag", description = "Strong configuration validator",
                    schema = @Schema(type = "string")))
    @ApiResponse(responseCode = "412", description = "If-Match precondition failed",
            content = @Content(schema = @Schema(implementation = ApiError.class)))
    @PutMapping("/{id}")
    @Operation(summary = "Replace the configuration, optionally changing its lookup identity")
    public ResponseEntity<ConfigurationResponse> update(
            @PathVariable @Positive Long id, @Valid @RequestBody ConfigurationRequest request,
            @RequestHeader(value = "If-Match", required = false) String ifMatch) {
        return tagged(service.update(id, request, ifMatch), HttpStatus.OK);
    }

    @ApiResponse(responseCode = "204", description = "Deleted", content = @Content)
    @ApiResponse(responseCode = "412", description = "If-Match precondition failed",
            content = @Content(schema = @Schema(implementation = ApiError.class)))
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable @Positive Long id,
                       @RequestHeader(value = "If-Match", required = false) String ifMatch) {
        service.delete(id, ifMatch);
    }

    private ResponseEntity<ConfigurationResponse> tagged(ConfigurationResponse response, HttpStatus status) {
        return ResponseEntity.status(status).eTag(ConfigurationTag.of(response.id(), response.version())).body(response);
    }
}
