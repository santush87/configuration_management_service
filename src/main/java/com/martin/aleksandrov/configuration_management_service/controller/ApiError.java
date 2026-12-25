package com.martin.aleksandrov.configuration_management_service.controller;

import java.time.Instant;
import java.util.List;

public record ApiError(int status, String message, List<String> details, Instant timestamp) {
}
