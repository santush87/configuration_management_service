package com.martin.aleksandrov.configuration_management_service.dto;

import java.util.List;

public record ConfigurationPage(List<ConfigurationResponse> content, int page, int size,
                                long totalElements, int totalPages, boolean first, boolean last) {
    public ConfigurationPage {
        content = List.copyOf(content);
    }
}
