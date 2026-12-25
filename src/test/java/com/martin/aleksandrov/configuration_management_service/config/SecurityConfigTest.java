package com.martin.aleksandrov.configuration_management_service.config;

import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.JwtException;

import static com.martin.aleksandrov.configuration_management_service.config.JwtFixture.claims;
import static com.martin.aleksandrov.configuration_management_service.config.JwtFixture.sign;
import static com.martin.aleksandrov.configuration_management_service.config.JwtFixture.startJwks;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SecurityConfigTest {
    private final SecurityConfig security = new SecurityConfig();

    @Test
    void rejectsMissingSettingsAndAmbiguousDevelopmentCredentials() {
        assertThatThrownBy(() -> security.decoder("", "", "")).isInstanceOf(IllegalArgumentException.class);
        var duplicate = java.util.UUID.randomUUID().toString();
        assertThatThrownBy(() -> security.local(duplicate, duplicate, duplicate))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void verifiesRealSignaturesIssuerAudienceAndLifetime() throws Exception {
        RSAKey key = new RSAKeyGenerator(2048).keyID("test").generate();
        var server = startJwks(key);
        try {
            var decoder = security.decoder("https://issuer.example", "cms",
                    "http://127.0.0.1:" + server.getAddress().getPort() + "/keys");
            var valid = claims().build();
            var authentication = security.converter().convert(decoder.decode(sign(key, valid)));
            assertThat(authentication.getAuthorities()).extracting("authority").contains("ROLE_CONFIG_READER");
            assertThatThrownBy(() -> decoder.decode(sign(new RSAKeyGenerator(2048).generate(), valid)))
                    .isInstanceOf(JwtException.class);
            for (var invalid : List.of(claims().issuer("https://wrong.example"), claims().audience("other"),
                    claims().expirationTime(null), claims().expirationTime(Date.from(Instant.now().minusSeconds(120))),
                    claims().notBeforeTime(Date.from(Instant.now().plusSeconds(120))))) {
                assertThatThrownBy(() -> decoder.decode(sign(key, invalid.build()))).isInstanceOf(JwtException.class);
            }
        } finally {
            server.stop(0);
        }
    }
}
