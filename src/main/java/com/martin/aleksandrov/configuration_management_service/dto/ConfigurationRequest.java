package com.martin.aleksandrov.configuration_management_service.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

@Data
public class ConfigurationRequest {
    @NotBlank
    private String application;
    @NotBlank
    private String environment;
    @NotBlank
    private String configKey;
    @NotBlank
    private String configValue;
}
