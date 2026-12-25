package com.martin.aleksandrov.configuration_management_service;

import com.martin.aleksandrov.configuration_management_service.config.JwtFixture;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.sun.net.httpserver.HttpServer;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@ActiveProfiles(value = "jwt", inheritProfiles = false)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class JwtApiTest extends DatabaseTest {
    private static HttpServer jwks;
    private static String reader;
    private static String admin;

    @DynamicPropertySource
    static void issuer(DynamicPropertyRegistry registry) throws Exception {
        var key = new RSAKeyGenerator(2048).keyID("test").generate();
        reader = JwtFixture.sign(key, JwtFixture.claims().build());
        admin = JwtFixture.sign(key, JwtFixture.claims()
                .claim("roles", List.of("CONFIG_ADMIN")).build());
        jwks = JwtFixture.startJwks(key);
        registry.add("app.security.issuer", () -> "https://issuer.example");
        registry.add("app.security.audience", () -> "cms");
        registry.add("app.security.jwks", () -> "http://127.0.0.1:" + jwks.getAddress().getPort() + "/keys");
    }

    @AfterAll
    static void stopServer() {
        if (jwks != null) jwks.stop(0);
    }

    @Test
    void resourceServerAcceptsSignedTokensAndRejectsLocalCredentials(@LocalServerPort int port) {
        var http = RestClient.create("http://localhost:" + port);
        assertThat(http.get().uri("/api/configurations/page").headers(h -> h.setBearerAuth(reader))
                .retrieve().requiredBody(String.class)).contains("totalElements");
        assertThatThrownBy(() -> http.get().uri("/api/configurations").headers(h -> h.setBearerAuth(ADMIN))
                .retrieve().toBodilessEntity()).isInstanceOf(HttpClientErrorException.Unauthorized.class);
        assertThatThrownBy(() -> http.get().uri("/v3/api-docs").headers(h -> h.setBearerAuth(reader))
                .retrieve().toBodilessEntity()).isInstanceOf(HttpClientErrorException.Forbidden.class);
        assertThat(http.get().uri("/v3/api-docs").headers(h -> h.setBearerAuth(admin))
                .retrieve().requiredBody(String.class)).contains("bearer");
    }
}
