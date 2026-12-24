package com.investiq.equities.exception;

import org.springframework.http.HttpStatus;

public final class EquityReadPathException extends RuntimeException {
    private final HttpStatus status;
    private final String code;

    public EquityReadPathException(HttpStatus status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public EquityReadPathException(
        HttpStatus status,
        String code,
        String message,
        Throwable cause
    ) {
        super(message, cause);
        this.status = status;
        this.code = code;
    }

    public HttpStatus status() {
        return status;
    }

    public String code() {
        return code;
    }
}
