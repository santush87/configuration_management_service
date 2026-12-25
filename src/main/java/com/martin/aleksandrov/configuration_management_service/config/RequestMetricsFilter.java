package com.martin.aleksandrov.configuration_management_service.config;

import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
public class RequestMetricsFilter extends OncePerRequestFilter {
    private final MeterRegistry metrics;

    public RequestMetricsFilter(MeterRegistry metrics) {
        this.metrics = metrics;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String id = UUID.randomUUID().toString();
        response.setHeader("X-Request-ID", id);
        try (var ignored = MDC.putCloseable("requestId", id)) {
            chain.doFilter(request, response);
        } finally {
            if (request.getRequestURI().startsWith("/api/configurations")) {
                String operation = switch (request.getMethod()) {
                    case "GET", "POST", "PUT", "DELETE" -> request.getMethod();
                    default -> "OTHER";
                };
                metrics.counter("configuration.requests", "method", operation,
                        "status", response.getStatus() / 100 + "xx").increment();
            }
        }
    }
}
