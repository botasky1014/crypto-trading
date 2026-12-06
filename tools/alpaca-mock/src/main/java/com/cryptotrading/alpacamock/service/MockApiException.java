package com.cryptotrading.alpacamock.service;

import org.springframework.http.HttpStatus;

/** An Alpaca-style error response: HTTP status plus the {@code code} / {@code message} body. */
public class MockApiException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final HttpStatus status;
    private final int code;

    public MockApiException(HttpStatus status, int code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public static MockApiException notFound(String message) {
        return new MockApiException(HttpStatus.NOT_FOUND, 40410000, message);
    }

    public static MockApiException unprocessable(String message) {
        return new MockApiException(HttpStatus.UNPROCESSABLE_CONTENT, 42210000, message);
    }

    public static MockApiException forbidden(String message) {
        return new MockApiException(HttpStatus.FORBIDDEN, 40310000, message);
    }

    public static MockApiException badRequest(String message) {
        return new MockApiException(HttpStatus.BAD_REQUEST, 40010000, message);
    }

    public HttpStatus status() {
        return status;
    }

    public int code() {
        return code;
    }
}
