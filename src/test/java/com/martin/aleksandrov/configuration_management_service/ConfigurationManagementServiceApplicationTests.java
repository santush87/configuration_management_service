package com.martin.aleksandrov.configuration_management_service;

import com.martin.aleksandrov.configuration_management_service.client.ConfigurationClient;
import com.martin.aleksandrov.configuration_management_service.client.ConfigurationClientException;
import com.martin.aleksandrov.configuration_management_service.dto.ConfigurationRequest;
import com.martin.aleksandrov.configuration_management_service.dto.ConfigurationResponse;
import com.martin.aleksandrov.configuration_management_service.model.ConfigurationEvent;
import com.martin.aleksandrov.configuration_management_service.service.ConfigurationService;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.kafka.KafkaContainer;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"app.kafka.enabled=true", "app.kafka.topic=config-updates"})
class ConfigurationManagementServiceApplicationTests extends DatabaseTest {
    private static final String PATH = "/api/configurations";
    @Container
    static final KafkaContainer kafka = new KafkaContainer("apache/kafka:4.4.0");

    @DynamicPropertySource
    static void kafkaProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.kafka.bootstrap-servers", kafka::getBootstrapServers);
    }

    @LocalServerPort int port;
    @Autowired JsonMapper json;
    @Autowired ConfigurationService service;
    @Autowired TransactionTemplate transactions;
    private RestClient http;
    private ConfigurationClient client;

    @BeforeEach
    void connect() {
        String base = "http://localhost:" + port;
        http = RestClient.builder().baseUrl(base).defaultHeaders(h -> h.setBearerAuth(ADMIN)).build();
        client = new ConfigurationClient(base, () -> ADMIN);
    }

    @Test
    void localRolesAndOperationalEndpointsAreSeparated() {
        var base = "http://localhost:" + port;
        var anonymous = RestClient.create(base);
        var reader = new ConfigurationClient(base, () -> READER);
        var writer = new ConfigurationClient(base, () -> WRITER);
        var request = new ConfigurationRequest("roles", "dev", "key", "on");
        assertThat(anonymous.get().uri("/actuator/health").retrieve().requiredBody(String.class))
                .contains("UP").doesNotContain("redis", "db", "components");
        assertThatThrownBy(() -> anonymous.get().uri(PATH).retrieve().toBodilessEntity())
                .isInstanceOfSatisfying(HttpClientErrorException.class, failure -> {
                    assertThat(failure.getStatusCode().value()).isEqualTo(401);
                    assertThat(failure.getResponseBodyAsString()).contains("timestamp", "details");
                    assertThat(failure.getResponseHeaders().getFirst("X-Request-ID")).isNotBlank();
                });
        expectStatus(401, () -> new ConfigurationClient(base, () -> "unknown").list(null, null));
        expectStatus(403, () -> reader.create(request));
        var created = writer.create(request);
        assertThat(reader.getById(created.id())).isEqualTo(created);
        assertThat(writer.list("roles", null)).containsExactly(created);
        expectStatus(403, () -> reader.update(created.id(), request));
        writer.update(created.id(), new ConfigurationRequest("roles", "dev", "key", "off"));
        expectStatus(403, () -> writer.delete(created.id()));
        client.delete(created.id());
        var retry = "/api/outbox/" + java.util.UUID.randomUUID() + "/retry";
        assertThatThrownBy(() -> anonymous.post().uri(retry).headers(h -> h.setBearerAuth(WRITER))
                .retrieve().toBodilessEntity()).isInstanceOf(HttpClientErrorException.Forbidden.class);
        assertThatThrownBy(() -> http.post().uri(retry).retrieve().toBodilessEntity())
                .isInstanceOf(HttpClientErrorException.Conflict.class);
        assertThatThrownBy(() -> anonymous.get().uri("/actuator/prometheus").headers(h -> h.setBearerAuth(READER))
                .retrieve().toBodilessEntity()).isInstanceOf(HttpClientErrorException.Forbidden.class);
    }

    private void expectStatus(int status, org.assertj.core.api.ThrowableAssert.ThrowingCallable operation) {
        assertThatThrownBy(operation).isInstanceOfSatisfying(ConfigurationClientException.class,
                failure -> assertThat(failure.status()).isEqualTo(status));
    }

    @Test
    void conditionalRequestsProtectUpdatesAndDeletes() {
        var request = new ConfigurationRequest("etag", "dev", "key", "original");
        long id = client.create(request).id();
        client.update(id, new ConfigurationRequest("etag", "dev", "key", "v1"));
        var a = client.getVersioned(id);
        var b = client.getVersioned(id);
        assertThat(a.configuration().version()).isOne();
        assertThat(b.etag()).isEqualTo(a.etag()).startsWith("\"").endsWith("\"");
        assertThat(client.getIfChanged(id, a.etag())).isEmpty();
        assertThat(client.getIfChanged(id, "W/" + a.etag())).isEmpty();
        expectStatus(412, () -> client.update(id, request, "W/" + a.etag()));
        var winner = client.update(id, new ConfigurationRequest("etag", "dev", "key", "winner"),
                "\"other\", " + a.etag());
        expectStatus(412, () -> client.update(id, request, b.etag()));
        expectStatus(412, () -> client.delete(id, b.etag()));
        var current = client.getIfChanged(id, b.etag()).orElseThrow();
        assertThat(current.configuration()).isEqualTo(winner);
        client.delete(id, "*");
        expectStatus(412, () -> client.delete(id, current.etag()));
    }

    @Test
    void filteredPagesHaveDeterministicTiesAndBoundaries() {
        var one = client.create(new ConfigurationRequest("page+test", "only", "z", "value"));
        var two = client.create(new ConfigurationRequest("page+test", "only", "a+", "value"));
        client.create(new ConfigurationRequest("page+test", "other", "a+", "value"));
        var reader = new ConfigurationClient("http://localhost:" + port, () -> READER);
        var first = reader.page("page+test", "only", null, 0, 1, "environment", "desc");
        assertThat(first.content()).containsExactly(one);
        assertThat(first.first()).isTrue();
        assertThat(first.last()).isFalse();
        assertThat(first.totalElements()).isEqualTo(2);
        assertThat(first.totalPages()).isEqualTo(2);
        assertThat(reader.page(null, "only", null, 1, 1, "environment", "asc").content()).containsExactly(two);
        assertThat(reader.page("page+test", "only", "a+", 0, 100, "id", "desc").content()).containsExactly(two);
        assertThat(reader.page("page+test", "only", null, 0, 20, "id", "desc").content()).containsExactly(two, one);
        assertThat(reader.page("page+test", null, null, 9, 20, "id", "asc").content()).isEmpty();
        var defaults = http.get().uri(PATH + "/page").retrieve().requiredBody(com.martin.aleksandrov.configuration_management_service.dto.ConfigurationPage.class);
        assertThat(defaults.size()).isEqualTo(20);
        assertThat(defaults.page()).isZero();
    }

    @Test
    void sdkRoundTripsSpecialCharactersAndAllFilterCombinations() {
        String app = "orders+eu";
        String key = "a+b /?&=#%";
        var created = client.create(new ConfigurationRequest(app, "sandbox", key, "☕"));
        assertThat(client.getByKey(app, "sandbox", key)).isEqualTo(created);
        assertThat(client.getById(created.id())).isEqualTo(created);
        assertThat(client.list(app, null)).containsExactly(created);
        assertThat(client.list(null, "sandbox")).containsExactly(created);
        assertThat(client.list(app, "sandbox")).containsExactly(created);
        assertThat(client.list(null, null)).contains(created);
        assertThat(client.list(app, "missing")).isEmpty();
        var renamed = client.update(created.id(), new ConfigurationRequest(app, "sandbox", "next", "ok"));
        assertThat(renamed.id()).isEqualTo(created.id());
        assertThat(client.getByKey(app, "sandbox", "next")).isEqualTo(renamed);
        assertThatThrownBy(() -> client.getByKey(app, "sandbox", key))
                .isInstanceOfSatisfying(ConfigurationClientException.class, ex -> assertThat(ex.status()).isEqualTo(404));
        client.delete(created.id());
        assertThatThrownBy(() -> client.getById(created.id())).isInstanceOf(ConfigurationClientException.class);
    }

    @Test
    void httpStatusCodesAndDuplicateConflict() {
        var request = new ConfigurationRequest("api", "test", "unique", "enabled");
        var response = http.post().uri(PATH).body(request).retrieve().toEntity(ConfigurationResponse.class);
        assertThat(response.getStatusCode().value()).isEqualTo(201);
        assertThatThrownBy(() -> client.create(request))
                .isInstanceOfSatisfying(ConfigurationClientException.class, ex -> assertThat(ex.status()).isEqualTo(409));
        var deletion = http.delete().uri(PATH + "/{id}", response.getBody().id()).retrieve().toBodilessEntity();
        assertThat(deletion.getStatusCode().value()).isEqualTo(204);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/page?page=-1", "/page?size=0", "/page?size=101", "/page?sort=configValue",
            "/page?sort=id,desc", "/page?direction=sideways", "/page?configKey=", "/page?page=2147483647",
            "/0", "/abc", "?application=", "?environment=%20", "/lookup?key=a",
            "/lookup?application=b&environment=dev&key="})
    void invalidParametersReturnApiErrors(String path) {
        assertThatThrownBy(() -> http.get().uri(PATH + path.replace("%20", " ")).retrieve().toBodilessEntity())
                .isInstanceOfSatisfying(HttpClientErrorException.class, failure -> {
                    assertThat(failure.getStatusCode().value()).isEqualTo(400);
                    assertThat(json.readTree(failure.getResponseBodyAsString()).path("status").asInt()).isEqualTo(400);
                });
    }

    @Test
    void rejectsMalformedBlankAndOversizedFieldsWithoutEchoingTheValue() {
        for (String body : List.of("{", "{}", json.writeValueAsString(
                new ConfigurationRequest(" ", "z".repeat(51), "k".repeat(151), "private-value")),
                json.writeValueAsString(new ConfigurationRequest("a".repeat(101), "dev", "key", " ")))) {
            assertThatThrownBy(() -> http.post().uri(PATH).contentType(MediaType.APPLICATION_JSON)
                    .body(body).retrieve().toBodilessEntity())
                    .isInstanceOfSatisfying(HttpClientErrorException.class, failure -> {
                        assertThat(failure.getStatusCode().value()).isEqualTo(400);
                        assertThat(failure.getResponseBodyAsString()).contains("timestamp", "details")
                                .doesNotContain("private-value");
                    });
        }
    }

    @Test
    void documentsTheApiAndExposesOperationalEndpoints() {
        var document = json.readTree(http.get().uri("/v3/api-docs").retrieve().requiredBody(String.class));
        var paths = document.path("paths");
        assertThat(paths.path(PATH).path("post").path("responses").has("201")).isTrue();
        assertThat(paths.path(PATH + "/lookup").path("get").path("responses").has("304")).isTrue();
        assertThat(paths.path(PATH + "/{id}").path("get").path("parameters").toString()).contains("If-None-Match");
        assertThat(paths.path(PATH + "/{id}").path("put").path("responses").has("412")).isTrue();
        assertThat(paths.path(PATH + "/{id}").path("delete").path("responses").has("412")).isTrue();
        assertThat(paths.path("/api/outbox/{eventId}/retry").path("post").path("responses").has("204")).isTrue();
        assertThat(document.path("components").path("schemas").has("ConfigurationRequest")).isTrue();
        assertThat(http.get().uri("/swagger-ui/index.html").retrieve().requiredBody(String.class))
                .contains("Swagger UI");
        assertThat(http.get().uri("/actuator/health").retrieve().requiredBody(String.class))
                .contains("UP", "redis", "db");
        assertThat(http.get().uri("/actuator/metrics").retrieve().requiredBody(String.class))
                .contains("jvm.memory.used");
        assertThat(http.get().uri("/actuator/prometheus").retrieve().requiredBody(String.class))
                .contains("jvm_memory_used_bytes");
    }

    @Test
    void kafkaContainsOnlyCommittedTransitionsWithStableIdAndFlushedVersions() {
        var created = client.create(new ConfigurationRequest("events", "dev", "one", "private-value"));
        transactions.executeWithoutResult(status -> {
            service.update(created.id(), new ConfigurationRequest("events", "dev", "rolled-back", "unused"));
            status.setRollbackOnly();
        });
        var updated = client.update(created.id(), new ConfigurationRequest("events", "dev", "two", "changed"));
        assertThat(client.getById(created.id())).isEqualTo(updated);
        client.delete(created.id());

        var partition = new TopicPartition("config-updates", 0);
        var events = new ArrayList<ConfigurationEvent>();
        try (var consumer = new KafkaConsumer<String, String>(Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers(),
                ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false,
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class))) {
            consumer.assign(List.of(partition));
            consumer.seekToBeginning(List.of(partition));
            // DELETED is the barrier for this ID on the single publication worker and partition.
            await().pollInSameThread().atMost(Duration.ofSeconds(30)).until(() -> {
                for (var record : consumer.poll(Duration.ofMillis(300))) {
                    var event = json.readValue(record.value(), ConfigurationEvent.class);
                    if (event.id().equals(created.id())) {
                        assertThat(record.key()).isEqualTo(created.id().toString());
                        assertThat(record.value()).doesNotContain("configValue", "private-value");
                        events.add(event);
                    }
                }
                return events.stream().anyMatch(event -> event.eventType() == ConfigurationEvent.Type.DELETED);
            });
        }
        assertThat(events).extracting(ConfigurationEvent::eventId).doesNotHaveDuplicates().doesNotContainNull();
        assertThat(events).extracting(ConfigurationEvent::eventSequence).isSorted().doesNotHaveDuplicates();
        assertThat(events).extracting(ConfigurationEvent::eventType).containsExactly(
                ConfigurationEvent.Type.CREATED, ConfigurationEvent.Type.UPDATED, ConfigurationEvent.Type.DELETED);
        assertThat(events).extracting(ConfigurationEvent::configKey).containsExactly("one", "two", "two");
        assertThat(events).extracting(ConfigurationEvent::version)
                .containsExactly(created.version(), updated.version(), updated.version());
        assertThat(updated.version()).isEqualTo(created.version() + 1);
    }
}
