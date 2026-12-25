package com.martin.aleksandrov.configuration_management_service.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record ConfigurationRequest(
        @NotBlank @Size(max = 100) @Pattern(regexp = "[^\\x00]*") String application,
        @NotBlank @Size(max = 50) @Pattern(regexp = "[^\\x00]*") String environment,
        @NotBlank @Size(max = 150) @Pattern(regexp = "[^\\x00]*") String configKey,
        @NotBlank @Pattern(regexp = "[^\\x00]*") String configValue
) {
    @Override
    public String toString() {
        return "ConfigurationRequest[redacted]";
    }
}
