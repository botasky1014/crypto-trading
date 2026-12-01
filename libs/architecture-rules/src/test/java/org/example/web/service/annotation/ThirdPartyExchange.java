package org.example.web.service.annotation;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

/**
 * Stands for a library annotation in a package named like a layer, e.g. Spring's
 * {@code org.springframework.web.service.annotation.HttpExchange}: using it is not a layer violation.
 */
@Retention(RetentionPolicy.RUNTIME)
public @interface ThirdPartyExchange {}
