package com.martin.aleksandrov.configuration_management_service.controller;

import com.martin.aleksandrov.configuration_management_service.service.Outbox;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class OutboxController {
    private final Outbox outbox;

    public OutboxController(Outbox outbox) {
        this.outbox = outbox;
    }

    @ApiResponse(responseCode = "204", description = "Requeued", content = @Content)
    @ApiResponse(responseCode = "409", description = "Not eligible for recovery", useReturnTypeSchema = true)
    @PostMapping("/api/outbox/{eventId}/retry")
    @Operation(summary = "Reset a failed event for ordered redelivery (CONFIG_ADMIN, full mode)")
    public ResponseEntity<ApiError> retry(@PathVariable UUID eventId) {
        if (outbox.requeue(eventId)) return ResponseEntity.noContent().build();
        return ResponseEntity.status(409).body(new ApiError(409, "Event cannot be requeued", List.of(), Instant.now()));
    }
}
