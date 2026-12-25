package com.martin.aleksandrov.configuration_management_service.controller;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.assertj.core.api.Assertions.assertThat;

class GlobalExceptionHandlerTest {
    @Test
    void optimisticConflictAfterValidationHonoursTheRequestCondition() {
        var metrics = new SimpleMeterRegistry();
        var handler = new GlobalExceptionHandler(metrics);
        var request = new MockHttpServletRequest();
        assertThat(handler.conflict(request).getStatusCode().value()).isEqualTo(409);
        request.addHeader("If-Match", "\"json1-1-0\"");
        assertThat(handler.conflict(request).getStatusCode().value()).isEqualTo(412);
        assertThat(metrics.get("configuration.conflicts").tag("type", "optimistic").counter().count()).isEqualTo(2);
    }
}
