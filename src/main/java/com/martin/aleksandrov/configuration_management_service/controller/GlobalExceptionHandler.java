package com.martin.aleksandrov.configuration_management_service.controller;

import com.martin.aleksandrov.configuration_management_service.exception.ConfigurationNotFoundException;
import com.martin.aleksandrov.configuration_management_service.exception.DuplicateConfigurationException;
import com.martin.aleksandrov.configuration_management_service.exception.PreconditionFailedException;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.List;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestControllerAdvice
public class GlobalExceptionHandler {
    private final MeterRegistry metrics;

    public GlobalExceptionHandler(MeterRegistry metrics) {
        this.metrics = metrics;
    }

    @ExceptionHandler(PreconditionFailedException.class)
    ResponseEntity<ApiError> stale() {
        metrics.counter("configuration.conflicts", "type", "precondition").increment();
        return error(HttpStatus.PRECONDITION_FAILED, "The configuration no longer matches the supplied ETag");
    }

    @ExceptionHandler(ConfigurationNotFoundException.class)
    ResponseEntity<ApiError> notFound(ConfigurationNotFoundException failure) {
        return error(HttpStatus.NOT_FOUND, failure.getMessage());
    }

    @ExceptionHandler(DuplicateConfigurationException.class)
    ResponseEntity<ApiError> duplicate(DuplicateConfigurationException failure) {
        return error(HttpStatus.CONFLICT, failure.getMessage());
    }

    @ExceptionHandler(OptimisticLockingFailureException.class)
    ResponseEntity<ApiError> conflict(HttpServletRequest request) {
        metrics.counter("configuration.conflicts", "type", "optimistic").increment();
        var status = request.getHeader("If-Match") == null ? HttpStatus.CONFLICT : HttpStatus.PRECONDITION_FAILED;
        return error(status, "Configuration changed concurrently. Reload before retrying.");
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<ApiError> validation(MethodArgumentNotValidException failure) {
        var fields = failure.getBindingResult().getFieldErrors().stream()
                .map(field -> field.getField() + " " + field.getDefaultMessage())
                .distinct().sorted().toList();
        return ResponseEntity.badRequest().body(new ApiError(400, "Validation failed", fields, Instant.now()));
    }

    @ExceptionHandler({HandlerMethodValidationException.class, MethodArgumentTypeMismatchException.class,
            MissingServletRequestParameterException.class})
    ResponseEntity<ApiError> invalidParameter() {
        return error(HttpStatus.BAD_REQUEST, "Invalid or missing request parameter");
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<ApiError> malformedBody() {
        return error(HttpStatus.BAD_REQUEST, "Invalid JSON request body");
    }

    private ResponseEntity<ApiError> error(HttpStatus status, String message) {
        return ResponseEntity.status(status).body(new ApiError(status.value(), message, List.of(), Instant.now()));
    }
}
