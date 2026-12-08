package com.cryptotrading.common.audit;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Leaves the property out of audit snapshots (design.md 5.9.2: secrets, tokens and ciphertexts are never recorded).
 * Properties whose names look like secrets ({@code password}, {@code secret}, {@code token}, {@code apiKey}, {@code
 * keyId}, {@code credential}, {@code ciphertext}, ...) are left out without the annotation; use it for the others.
 * Only affects audit snapshots, not API responses.
 */
@Target({ElementType.FIELD, ElementType.METHOD, ElementType.RECORD_COMPONENT})
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface AuditMasked {}
