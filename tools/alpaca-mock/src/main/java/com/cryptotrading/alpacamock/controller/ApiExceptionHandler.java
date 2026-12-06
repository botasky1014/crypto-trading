package com.cryptotrading.alpacamock.controller;

import com.cryptotrading.alpacamock.model.dto.ApiError;
import com.cryptotrading.alpacamock.service.MockApiException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/** Errors in Alpaca's format ({@code {"code": ..., "message": ...}}) instead of Spring's. */
@RestControllerAdvice
public class ApiExceptionHandler {

    @ExceptionHandler(MockApiException.class)
    public ResponseEntity<ApiError> mockError(MockApiException e) {
        return ResponseEntity.status(e.status()).body(new ApiError(e.code(), String.valueOf(e.getMessage())));
    }

    @ExceptionHandler({
        HttpMessageNotReadableException.class,
        MissingServletRequestParameterException.class,
        MethodArgumentTypeMismatchException.class
    })
    public ResponseEntity<ApiError> badRequest(Exception e) {
        return ResponseEntity.badRequest().body(new ApiError(40010000, "invalid request: " + e.getMessage()));
    }

    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ApiError> notFound(NoResourceFoundException e) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(new ApiError(40410000, "endpoint not found: " + e.getResourcePath()));
    }
}
