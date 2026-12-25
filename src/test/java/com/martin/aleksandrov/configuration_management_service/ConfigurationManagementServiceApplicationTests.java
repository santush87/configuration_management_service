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
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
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
