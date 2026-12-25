package com.martin.aleksandrov.configuration_management_service.client;

import com.martin.aleksandrov.configuration_management_service.dto.ConfigurationPage;
import com.martin.aleksandrov.configuration_management_service.dto.ConfigurationRequest;
import com.martin.aleksandrov.configuration_management_service.dto.ConfigurationResponse;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.util.UriBuilder;

public class ConfigurationClient {
    private static final String PATH = "/api/configurations";
    private static final ParameterizedTypeReference<List<ConfigurationResponse>> LIST =
            new ParameterizedTypeReference<>() {};
    private final RestClient restClient;
    private final Supplier<String> token;

    public ConfigurationClient(String baseUrl) {
        this(baseUrl, () -> null);
    }

    public ConfigurationClient(String baseUrl, Supplier<String> token) {
        this(baseUrl, Duration.ofSeconds(3), Duration.ofSeconds(10), token);
    }

    public ConfigurationClient(String baseUrl, Duration connectTimeout, Duration readTimeout) {
        this(baseUrl, connectTimeout, readTimeout, () -> null);
    }

    public ConfigurationClient(String baseUrl, Duration connectTimeout, Duration readTimeout, Supplier<String> token) {
        var http = HttpClient.newBuilder().connectTimeout(connectTimeout).build();
        var factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(readTimeout);
        this.restClient = RestClient.builder().baseUrl(baseUrl).requestFactory(factory).build();
        this.token = Objects.requireNonNull(token);
    }

    public ConfigurationClient(RestClient restClient) {
        this(restClient, () -> null);
    }

    public ConfigurationClient(RestClient restClient, Supplier<String> token) {
        this.restClient = Objects.requireNonNull(restClient);
        this.token = Objects.requireNonNull(token);
    }

    public ConfigurationResponse getByKey(String application, String environment, String key) {
        return call(() -> retrieve(restClient.get().uri(PATH + "/lookup?application={app}&environment={env}&key={key}",
                application, environment, key)).requiredBody(ConfigurationResponse.class));
    }

    public ConfigurationResponse getById(long id) {
        return call(() -> retrieve(restClient.get().uri(PATH + "/{id}", id)).requiredBody(ConfigurationResponse.class));
    }

    public VersionedConfiguration getVersioned(long id) {
        return getIfChanged(id, null).orElseThrow(ConfigurationTransportException::new);
    }

    public Optional<VersionedConfiguration> getIfChanged(long id, String etag) {
        return call(() -> {
            var request = restClient.get().uri(PATH + "/{id}", id);
            if (etag != null) {
                request.header(HttpHeaders.IF_NONE_MATCH, etag);
            }
            var response = retrieve(request, etag != null).toEntity(ConfigurationResponse.class);
            if (response.getStatusCode().value() == 304) {
                return Optional.empty();
            }
            if (response.getBody() == null || response.getHeaders().getETag() == null) {
                throw new ConfigurationTransportException();
            }
            return Optional.of(new VersionedConfiguration(response.getBody(), response.getHeaders().getETag()));
        });
    }

    public List<ConfigurationResponse> list(String application, String environment) {
        return call(() -> retrieve(restClient.get().uri(builder ->
                filtered(builder.path(PATH), application, environment, null))).requiredBody(LIST));
    }

    public ConfigurationPage page(String application, String environment, String configKey,
                                  int page, int size, String sort, String direction) {
        return call(() -> retrieve(restClient.get().uri(builder -> filtered(builder.path(PATH + "/page")
                .queryParam("page", page).queryParam("size", size)
                .queryParam("sort", sort).queryParam("direction", direction),
                application, environment, configKey))).requiredBody(ConfigurationPage.class));
    }

    private URI filtered(UriBuilder uri, String application, String environment, String key) {
        var variables = new HashMap<String, String>();
        if (application != null) variables.put("application", application);
        if (environment != null) variables.put("environment", environment);
        if (key != null) variables.put("configKey", key);
        variables.keySet().forEach(name -> uri.queryParam(name, "{" + name + "}"));
        return uri.build(variables);
    }

    public ConfigurationResponse create(ConfigurationRequest request) {
        return call(() -> retrieve(restClient.post().uri(PATH).contentType(MediaType.APPLICATION_JSON).body(request))
                .requiredBody(ConfigurationResponse.class));
    }

    public ConfigurationResponse update(long id, ConfigurationRequest request) {
        return update(id, request, null);
    }

    public ConfigurationResponse update(long id, ConfigurationRequest request, String ifMatch) {
        return call(() -> retrieve(restClient.put().uri(PATH + "/{id}", id)
                .headers(headers -> applyCondition(headers, ifMatch))
                .contentType(MediaType.APPLICATION_JSON).body(request)).requiredBody(ConfigurationResponse.class));
    }

    public void delete(long id) {
        delete(id, null);
    }

    public void delete(long id, String ifMatch) {
        call(() -> retrieve(restClient.delete().uri(PATH + "/{id}", id)
                .headers(headers -> applyCondition(headers, ifMatch))).toBodilessEntity());
    }

    private void applyCondition(HttpHeaders headers, String ifMatch) {
        if (ifMatch != null) headers.set(HttpHeaders.IF_MATCH, ifMatch);
    }

    private RestClient.ResponseSpec retrieve(RestClient.RequestHeadersSpec<?> request) {
        return retrieve(request, false);
    }

    private RestClient.ResponseSpec retrieve(RestClient.RequestHeadersSpec<?> request, boolean conditional) {
        var bearer = token.get();
        if (bearer != null) request.headers(headers -> headers.setBearerAuth(bearer));
        return request.retrieve().onStatus(status -> !status.is2xxSuccessful()
                && !(conditional && status.value() == 304), (sent, response) -> {
            throw new ConfigurationClientException(response.getStatusCode().value());
        });
    }

    private <T> T call(Supplier<T> request) {
        try {
            return request.get();
        } catch (ConfigurationClientException failure) {
            throw failure;
        } catch (RestClientException failure) {
            // HTTP client exceptions can contain request URIs and response fragments.
            throw new ConfigurationTransportException();
        }
    }
}
