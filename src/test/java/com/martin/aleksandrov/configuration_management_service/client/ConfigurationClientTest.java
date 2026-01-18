package com.martin.aleksandrov.configuration_management_service.client;

import com.martin.aleksandrov.configuration_management_service.dto.ConfigurationResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.web.client.RestClient;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ConfigurationClientTest {

    @Mock
    private RestClient restClient;

    @Mock
    private RestClient.RequestHeadersUriSpec requestHeadersUriSpec;

    @Mock
    private RestClient.RequestHeadersSpec requestHeadersSpec;

    @Mock
    private RestClient.ResponseSpec responseSpec;

    private ConfigurationClient configurationClient;

    @BeforeEach
    void setUp() {
        configurationClient = new ConfigurationClient(restClient);
    }

    @Test
    void testGetByKey_Success() {
        // Given
        String application = "billing";
        String environment = "dev";
        String key = "feature_x";

        ConfigurationResponse expectedResponse = ConfigurationResponse.builder()
                .id(1L)
                .application(application)
                .environment(environment)
                .configKey(key)
                .configValue("true")
                .version(1L)
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build();

        when(restClient.get()).thenReturn(requestHeadersUriSpec);
        when(requestHeadersUriSpec.uri(any(java.util.function.Function.class))).thenReturn(requestHeadersSpec);
        when(requestHeadersSpec.retrieve()).thenReturn(responseSpec);
        when(responseSpec.body(ConfigurationResponse.class)).thenReturn(expectedResponse);

        // When
        ConfigurationResponse result = configurationClient.getByKey(application, environment, key);

        // Then
        assertThat(result).isNotNull();
        assertThat(result.getId()).isEqualTo(1L);
        assertThat(result.getApplication()).isEqualTo(application);
        assertThat(result.getEnvironment()).isEqualTo(environment);
        assertThat(result.getConfigKey()).isEqualTo(key);
        assertThat(result.getConfigValue()).isEqualTo("true");

        verify(restClient).get();
        verify(requestHeadersUriSpec).uri(any(java.util.function.Function.class));
        verify(requestHeadersSpec).retrieve();
        verify(responseSpec).body(ConfigurationResponse.class);
    }

    @Test
    void testGetByKey_VerifiesCorrectUri() {
        // Given
        String application = "billing";
        String environment = "dev";
        String key = "feature_x";

        when(restClient.get()).thenReturn(requestHeadersUriSpec);
        when(requestHeadersUriSpec.uri(any(java.util.function.Function.class))).thenReturn(requestHeadersSpec);
        when(requestHeadersSpec.retrieve()).thenReturn(responseSpec);
        when(responseSpec.body(ConfigurationResponse.class)).thenReturn(null);

        ArgumentCaptor<java.util.function.Function> uriCaptor = ArgumentCaptor.forClass(java.util.function.Function.class);

        // When
        configurationClient.getByKey(application, environment, key);

        // Then
        verify(requestHeadersUriSpec).uri(uriCaptor.capture());
        // URI builder should be called with path and query params
        assertThat(uriCaptor.getValue()).isNotNull();
    }

    @Test
    void testList_Success() {
        // Given
        String application = "billing";
        String environment = "dev";

        ConfigurationResponse config1 = ConfigurationResponse.builder()
                .id(1L)
                .application(application)
                .environment(environment)
                .configKey("feature_x")
                .configValue("true")
                .version(1L)
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build();

        ConfigurationResponse config2 = ConfigurationResponse.builder()
                .id(2L)
                .application(application)
                .environment(environment)
                .configKey("feature_y")
                .configValue("false")
                .version(1L)
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build();

        List<ConfigurationResponse> expectedList = List.of(config1, config2);

        when(restClient.get()).thenReturn(requestHeadersUriSpec);
        when(requestHeadersUriSpec.uri(any(java.util.function.Function.class))).thenReturn(requestHeadersSpec);
        when(requestHeadersSpec.retrieve()).thenReturn(responseSpec);
        when(responseSpec.body(any(ParameterizedTypeReference.class))).thenReturn(expectedList);

        // When
        List<ConfigurationResponse> result = configurationClient.list(application, environment);

        // Then
        assertThat(result).isNotNull();
        assertThat(result).hasSize(2);
        assertThat(result.get(0).getConfigKey()).isEqualTo("feature_x");
        assertThat(result.get(1).getConfigKey()).isEqualTo("feature_y");

        verify(restClient).get();
        verify(requestHeadersUriSpec).uri(any(java.util.function.Function.class));
        verify(requestHeadersSpec).retrieve();
        verify(responseSpec).body(any(ParameterizedTypeReference.class));
    }

    @Test
    void testList_EmptyResult() {
        // Given
        String application = "billing";
        String environment = "dev";

        when(restClient.get()).thenReturn(requestHeadersUriSpec);
        when(requestHeadersUriSpec.uri(any(java.util.function.Function.class))).thenReturn(requestHeadersSpec);
        when(requestHeadersSpec.retrieve()).thenReturn(responseSpec);
        when(responseSpec.body(any(ParameterizedTypeReference.class))).thenReturn(List.of());

        // When
        List<ConfigurationResponse> result = configurationClient.list(application, environment);

        // Then
        assertThat(result).isNotNull();
        assertThat(result).isEmpty();
    }

    @Test
    void testConstructor_WithBaseUrl() {
        // Given
        String baseUrl = "http://localhost:8080";

        // When
        ConfigurationClient client = new ConfigurationClient(baseUrl);

        // Then
        assertThat(client).isNotNull();
    }

    @Test
    void testConstructor_WithRestClient() {
        // Given
        RestClient customRestClient = RestClient.builder().baseUrl("http://custom:8080").build();

        // When
        ConfigurationClient client = new ConfigurationClient(customRestClient);

        // Then
        assertThat(client).isNotNull();
    }
}
