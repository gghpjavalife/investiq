package com.investiq.shared.dto;

import java.time.Instant;
import java.util.List;

public record ApiError(
    boolean success,
    String code,
    String message,
    String correlationId,
    Instant timestamp,
    List<FieldErrorDetail> fieldErrors
) {
    public ApiError {
        fieldErrors = fieldErrors == null ? List.of() : List.copyOf(fieldErrors);
    }

    public record FieldErrorDetail(String field, String message) {
    }
}
