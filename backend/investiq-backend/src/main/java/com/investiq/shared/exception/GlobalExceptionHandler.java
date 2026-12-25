package com.investiq.shared.exception;

import com.investiq.shared.dto.ApiError;
import com.investiq.brokers.exception.BrokerDataException;
import com.investiq.brokers.exception.BrokerConfigurationValidationException;
import com.investiq.brokers.exception.BrokerIntegrationUnavailableException;
import com.investiq.brokers.service.CredentialVaultException;
import com.investiq.intelligence.exception.AiResponseException;
import com.investiq.intelligence.service.AiConfigurationValidationException;
import com.investiq.mutualfunds.exception.MutualFundValidationException;
import com.investiq.settings.exception.UserProfileSettingsValidationException;
import com.investiq.equities.exception.EquityReadPathException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolationException;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.server.ResponseStatusException;

@RestControllerAdvice
public class GlobalExceptionHandler {
    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(EquityReadPathException.class)
    ResponseEntity<ApiError> handleEquityReadPath(
        EquityReadPathException exception,
        HttpServletRequest request
    ) {
        return response(
            exception.status(),
            exception.code(),
            exception.getMessage(),
            List.of(),
            request
        );
    }

    @ExceptionHandler(AiResponseException.class)
    ResponseEntity<ApiError> handleAiResponse(
        AiResponseException exception,
        HttpServletRequest request
    ) {
        return response(
            HttpStatus.BAD_GATEWAY,
            "AI_RESPONSE_INVALID",
            exception.getMessage(),
            List.of(),
            request
        );
    }

    @ExceptionHandler(AiConfigurationValidationException.class)
    ResponseEntity<ApiError> handleAiConfigurationValidation(
        AiConfigurationValidationException exception,
        HttpServletRequest request
    ) {
        return response(
            HttpStatus.BAD_REQUEST,
            "AI_CONFIGURATION_INVALID",
            exception.getMessage(),
            List.of(),
            request
        );
    }

    @ExceptionHandler(MutualFundValidationException.class)
    ResponseEntity<ApiError> handleMutualFundValidation(
        MutualFundValidationException exception,
        HttpServletRequest request
    ) {
        return response(
            HttpStatus.BAD_REQUEST,
            "MUTUAL_FUND_VALIDATION_ERROR",
            exception.getMessage(),
            List.of(),
            request
        );
    }

    @ExceptionHandler(UserProfileSettingsValidationException.class)
    ResponseEntity<ApiError> handleUserProfileSettingsValidation(
        UserProfileSettingsValidationException exception,
        HttpServletRequest request
    ) {
        return response(
            HttpStatus.BAD_REQUEST,
            "USER_PROFILE_SETTINGS_INVALID",
            exception.getMessage(),
            List.of(),
            request
        );
    }

    @ExceptionHandler(BrokerIntegrationUnavailableException.class)
    ResponseEntity<ApiError> handleBrokerUnavailable(
        BrokerIntegrationUnavailableException exception,
        HttpServletRequest request
    ) {
        return response(
            HttpStatus.SERVICE_UNAVAILABLE,
            "BROKER_INTEGRATION_UNAVAILABLE",
            exception.getMessage(),
            List.of(),
            request
        );
    }

    @ExceptionHandler(CredentialVaultException.class)
    ResponseEntity<ApiError> handleBrokerCredentialsUnavailable(
        CredentialVaultException exception,
        HttpServletRequest request
    ) {
        return response(
            HttpStatus.SERVICE_UNAVAILABLE,
            "BROKER_CREDENTIALS_UNAVAILABLE",
            exception.getMessage(),
            List.of(),
            request
        );
    }

    @ExceptionHandler(BrokerDataException.class)
    ResponseEntity<ApiError> handleBrokerData(
        BrokerDataException exception,
        HttpServletRequest request
    ) {
        return response(
            HttpStatus.BAD_GATEWAY,
            "BROKER_RESPONSE_INVALID",
            exception.getMessage(),
            List.of(),
            request
        );
    }

    @ExceptionHandler(BrokerConfigurationValidationException.class)
    ResponseEntity<ApiError> handleBrokerConfigurationValidation(
        BrokerConfigurationValidationException exception,
        HttpServletRequest request
    ) {
        return response(
            HttpStatus.BAD_REQUEST,
            "BROKER_CONFIGURATION_INVALID",
            exception.getMessage(),
            List.of(),
            request
        );
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<ApiError> handleValidation(
        MethodArgumentNotValidException exception,
        HttpServletRequest request
    ) {
        List<ApiError.FieldErrorDetail> fieldErrors = exception
            .getBindingResult()
            .getFieldErrors()
            .stream()
            .map(error -> new ApiError.FieldErrorDetail(error.getField(), error.getDefaultMessage()))
            .toList();
        return response(
            HttpStatus.BAD_REQUEST,
            "VALIDATION_ERROR",
            "One or more fields are invalid",
            fieldErrors,
            request
        );
    }

    @ExceptionHandler(ConstraintViolationException.class)
    ResponseEntity<ApiError> handleConstraintViolation(
        ConstraintViolationException exception,
        HttpServletRequest request
    ) {
        return response(
            HttpStatus.BAD_REQUEST,
            "VALIDATION_ERROR",
            "One or more request values are invalid",
            List.of(),
            request
        );
    }

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<ApiError> handleResponseStatus(
        ResponseStatusException exception,
        HttpServletRequest request
    ) {
        int status = exception.getStatusCode().value();
        String code = switch (status) {
            case 400 -> "BAD_REQUEST";
            case 403 -> "FORBIDDEN";
            case 404 -> "NOT_FOUND";
            case 409 -> "CONFLICT";
            default -> "REQUEST_ERROR";
        };
        String message = exception.getReason() == null
            ? "The request could not be completed."
            : exception.getReason();
        return response(
            exception.getStatusCode(),
            code,
            message,
            List.of(),
            request
        );
    }

    @ExceptionHandler(QuantityOutOfRangeException.class)
    ResponseEntity<ApiError> handleQuantityOutOfRange(
        QuantityOutOfRangeException exception,
        HttpServletRequest request
    ) {
        return response(
            HttpStatus.BAD_REQUEST,
            "QUANTITY_OUT_OF_RANGE",
            exception.getMessage(),
            List.of(),
            request
        );
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<ApiError> handleUnexpected(
        Exception exception,
        HttpServletRequest request
    ) {
        String correlationId = correlationId(request);
        log.error("Unhandled request error correlationId={}", correlationId, exception);
        return response(
            HttpStatus.INTERNAL_SERVER_ERROR,
            "INTERNAL_ERROR",
            "An unexpected error occurred",
            List.of(),
            request
        );
    }

    private ResponseEntity<ApiError> response(
        HttpStatusCode status,
        String code,
        String message,
        List<ApiError.FieldErrorDetail> fieldErrors,
        HttpServletRequest request
    ) {
        String correlationId = correlationId(request);
        ApiError body = new ApiError(
            false,
            code,
            message,
            correlationId,
            java.time.Instant.now(),
            fieldErrors
        );
        return ResponseEntity.status(status).header("X-Correlation-ID", correlationId).body(body);
    }

    private String correlationId(HttpServletRequest request) {
        String supplied = request.getHeader("X-Correlation-ID");
        return supplied == null || supplied.isBlank()
            ? UUID.randomUUID().toString()
            : supplied;
    }
}
