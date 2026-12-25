package com.investiq.shared.exception;

import static org.assertj.core.api.Assertions.assertThat;

import com.investiq.shared.dto.ApiError;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.server.ResponseStatusException;

class GlobalExceptionHandlerTests {
    @Test
    void quantityOutOfRangeReturnsTypedBadRequest() {
        var response = new GlobalExceptionHandler().handleQuantityOutOfRange(
            new QuantityOutOfRangeException("Calculated quantity is out of range."),
            new MockHttpServletRequest()
        );

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        ApiError body = response.getBody();
        assertThat(body).isNotNull();
        assertThat(body.success()).isFalse();
        assertThat(body.code()).isEqualTo("QUANTITY_OUT_OF_RANGE");
        assertThat(body.message()).isEqualTo("Calculated quantity is out of range.");
    }

    @Test
    void responseStatusExceptionPreservesForbiddenStatus() {
        var response = new GlobalExceptionHandler().handleResponseStatus(
            new ResponseStatusException(HttpStatus.FORBIDDEN, "Operator authorization is required."),
            new MockHttpServletRequest()
        );

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().code()).isEqualTo("FORBIDDEN");
        assertThat(response.getBody().message()).isEqualTo("Operator authorization is required.");
    }
}
