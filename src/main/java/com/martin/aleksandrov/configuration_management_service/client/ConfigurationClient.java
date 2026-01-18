package com.martin.aleksandrov.configuration_management_service.client;

import com.martin.aleksandrov.configuration_management_service.dto.ConfigurationResponse;
import java.util.List;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.web.client.RestClient;

public class ConfigurationClient {

    private static final ParameterizedTypeReference<List<ConfigurationResponse>> LIST_TYPE =
            new ParameterizedTypeReference<>() {};

    private final RestClient restClient;

    public ConfigurationClient(String baseUrl) {
        this(RestClient.builder().baseUrl(baseUrl).build());
    }

    public ConfigurationClient(RestClient restClient) {
        this.restClient = restClient;
    }

    public ConfigurationResponse getByKey(String application, String environment, String key) {
        return restClient.get()
                .uri(uriBuilder -> uriBuilder
                        .path("/api/configurations/lookup")
                        .queryParam("application", application)
                        .queryParam("environment", environment)
                        .queryParam("key", key)
                        .build())
                .retrieve()
                .body(ConfigurationResponse.class);
    }

    public List<ConfigurationResponse> list(String application, String environment) {
        return restClient.get()
                .uri(uriBuilder -> uriBuilder
                        .path("/api/configurations")
                        .queryParam("application", application)
                        .queryParam("environment", environment)
                        .build())
                .retrieve()
                .body(LIST_TYPE);
    }
}
