package com.martin.aleksandrov.configuration_management_service.controller;

import java.time.Instant;
import java.util.List;
import lombok.Builder;
import lombok.Value;

@Value
@Builder
public class ApiError {
    int status;
    String message;
    List<String> details;
    Instant timestamp;
}
