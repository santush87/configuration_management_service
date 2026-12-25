package com.martin.aleksandrov.configuration_management_service.config;

import com.martin.aleksandrov.configuration_management_service.controller.ApiError;
import io.swagger.v3.oas.annotations.OpenAPIDefinition;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeType;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.security.SecurityScheme;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.DefaultOAuth2AuthenticatedPrincipal;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.oauth2.server.resource.introspection.BadOpaqueTokenException;
import org.springframework.security.oauth2.server.resource.introspection.OpaqueTokenIntrospector;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.util.Assert;
import tools.jackson.databind.json.JsonMapper;

@Configuration(proxyBeanMethods = false)
@SecurityScheme(name = "bearer", type = SecuritySchemeType.HTTP, scheme = "bearer")
@OpenAPIDefinition(security = @SecurityRequirement(name = "bearer"))
public class SecurityConfig {
    private static final String ADMIN = "CONFIG_ADMIN";
    private static final String WRITER = "CONFIG_WRITER";
    private static final String READER = "CONFIG_READER";
    private static final String API = "/api/configurations/**";

    @Bean
    @Profile("!local")
    JwtDecoder decoder(@Value("${app.security.issuer}") String issuer,
                       @Value("${app.security.audience}") String audience,
                       @Value("${app.security.jwks}") String jwks) {
        Assert.hasText(issuer, "An issuer is required");
        Assert.hasText(audience, "An audience is required");
        Assert.hasText(jwks, "A JWK set URI is required");
        var decoder = NimbusJwtDecoder.withJwkSetUri(jwks).build();
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<Jwt>(
                JwtValidators.createDefaultWithIssuer(issuer), new JwtTimestampValidator(Duration.ZERO),
                new JwtClaimValidator<Instant>("exp", java.util.Objects::nonNull),
                new JwtClaimValidator<List<String>>("aud", aud -> aud != null && aud.contains(audience))));
        return decoder;
    }

    JwtAuthenticationConverter converter() {
        var roles = new JwtGrantedAuthoritiesConverter();
        roles.setAuthoritiesClaimName("roles");
        roles.setAuthorityPrefix("ROLE_");
        var converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(roles);
        return converter;
    }

    @Bean
    @Profile("local")
    OpaqueTokenIntrospector local(@Value("${app.security.reader}") String reader,
                                  @Value("${app.security.writer}") String writer,
                                  @Value("${app.security.admin}") String admin) {
        // Check before creating the map. A duplicate-key exception could disclose a token.
        var tokens = new java.util.HashSet<>(List.of(reader, writer, admin));
        Assert.isTrue(tokens.size() == 3 && tokens.stream().allMatch(t -> t.matches("[A-Za-z0-9_-]{32,128}")),
                "Provide three distinct random local bearer tokens");
        var roles = Map.of(reader, READER, writer, WRITER, admin, ADMIN);
        return token -> {
            var role = roles.get(token);
            if (role == null) throw new BadOpaqueTokenException("Invalid local token");
            return new DefaultOAuth2AuthenticatedPrincipal("local-" + role, Map.of("sub", "local-" + role),
                    List.of(new SimpleGrantedAuthority("ROLE_" + role)));
        };
    }

    @Bean
    SecurityFilterChain api(HttpSecurity http, Environment environment, JsonMapper json,
                            ObjectProvider<OpaqueTokenIntrospector> introspector,
                            ObjectProvider<JwtDecoder> decoder) throws Exception {
        boolean development = environment.matchesProfiles("local");
        Assert.isTrue(!development || environment.getActiveProfiles().length == 1,
                "The local profile must be used alone");
        AuthenticationEntryPoint unauthorized = (request, response, cause) -> {
            response.setHeader("WWW-Authenticate", "Bearer");
            error(response, json, 401, "Authentication required");
        };
        AccessDeniedHandler denied = (request, response, cause) -> error(response, json, 403, "Access denied");
        return http.csrf(csrf -> csrf.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .requestCache(cache -> cache.disable())
                .exceptionHandling(errors -> errors.authenticationEntryPoint(unauthorized).accessDeniedHandler(denied))
                .authorizeHttpRequests(auth -> {
                    auth.dispatcherTypeMatchers(DispatcherType.ERROR).permitAll();
                    auth.requestMatchers(HttpMethod.GET, "/actuator/health", "/actuator/health/liveness",
                            "/actuator/health/readiness").permitAll();
                    var docs = auth.requestMatchers(HttpMethod.GET, "/swagger-ui/**", "/swagger-ui.html",
                            "/v3/api-docs", "/v3/api-docs/**", "/v3/api-docs.yaml");
                    if (development) docs.permitAll();
                    else docs.hasRole(ADMIN);
                    auth.requestMatchers(HttpMethod.GET, API).hasAnyRole(READER, WRITER, ADMIN)
                            .requestMatchers(HttpMethod.POST, API).hasAnyRole(WRITER, ADMIN)
                            .requestMatchers(HttpMethod.PUT, API).hasAnyRole(WRITER, ADMIN)
                            .requestMatchers(HttpMethod.DELETE, API).hasRole(ADMIN)
                            .requestMatchers(HttpMethod.POST, "/api/outbox/*/retry").hasRole(ADMIN)
                            .requestMatchers(HttpMethod.GET, "/actuator/**").hasRole(ADMIN)
                            .anyRequest().denyAll();
                })
                .oauth2ResourceServer(server -> {
                    server.authenticationEntryPoint(unauthorized).accessDeniedHandler(denied);
                    if (development) server.opaqueToken(o -> o.introspector(introspector.getObject()));
                    else server.jwt(jwt -> jwt.decoder(decoder.getObject()).jwtAuthenticationConverter(converter()));
                }).build();
    }

    private void error(HttpServletResponse response, JsonMapper json, int status, String message) throws IOException {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getOutputStream().write(json.writeValueAsBytes(new ApiError(status, message, List.of(), Instant.now())));
    }
}
