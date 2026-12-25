package com.martin.aleksandrov.configuration_management_service.client;

import com.martin.aleksandrov.configuration_management_service.dto.ConfigurationResponse;

public record VersionedConfiguration(ConfigurationResponse configuration, String etag) {}
