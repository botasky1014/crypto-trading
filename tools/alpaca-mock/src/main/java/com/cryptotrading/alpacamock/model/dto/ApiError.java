package com.cryptotrading.alpacamock.model.dto;

/** Alpaca error body: {@code {"code": 42210000, "message": "..."}}. */
public record ApiError(int code, String message) {}
