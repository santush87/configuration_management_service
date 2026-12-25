package com.martin.aleksandrov.configuration_management_service.client;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;

class ConfigurationClientTest {
    @Test
    void errorPreservesStatusWithoutIncludingTheBody() {
        var builder = RestClient.builder().baseUrl("http://localhost");
        var server = MockRestServiceServer.bindTo(builder).build();
        var client = new ConfigurationClient(builder.build());
        server.expect(requestTo("http://localhost/api/configurations?environment=qa"))
                .andRespond(withStatus(HttpStatus.BAD_GATEWAY).body("private-value"));
        assertThatThrownBy(() -> client.list(null, "qa"))
                .isInstanceOfSatisfying(ConfigurationClientException.class, failure -> {
                    assertThat(failure.status()).isEqualTo(502);
                    assertThat(failure).hasMessageNotContaining("private-value");
                });
        server.verify();
    }

    @Test
    void conditionalRequestsRefreshTheBearerToken() {
        var builder = RestClient.builder().baseUrl("http://localhost");
        var server = MockRestServiceServer.bindTo(builder).build();
        var tokens = new java.util.ArrayDeque<>(java.util.List.of("first", "second"));
        var client = new ConfigurationClient(builder.build(), tokens::remove);
        for (String token : java.util.List.of("first", "second")) {
            server.expect(requestTo("http://localhost/api/configurations/1"))
                    .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers
                            .header("Authorization", "Bearer " + token))
                    .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers
                            .header("If-None-Match", "\"tag\""))
                    .andRespond(withStatus(HttpStatus.NOT_MODIFIED));
        }
        assertThat(client.getIfChanged(1, "\"tag\"")).isEmpty();
        assertThat(client.getIfChanged(1, "\"tag\"")).isEmpty();
        server.verify();
    }

    @Test
    void readTimeoutBoundsAnUnresponsiveServer() throws Exception {
        var release = new CountDownLatch(1);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } finally {
                exchange.close();
            }
        });
        server.start();
        try {
            var client = new ConfigurationClient("http://127.0.0.1:" + server.getAddress().getPort(),
                    Duration.ofSeconds(2), Duration.ofMillis(200));
            assertThatThrownBy(() -> client.getById(1)).isInstanceOf(ConfigurationTransportException.class);
        } finally {
            release.countDown();
            server.stop(0);
        }
    }
}
