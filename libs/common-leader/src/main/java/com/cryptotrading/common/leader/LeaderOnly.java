package com.cryptotrading.common.leader;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Runs the annotated method (or every public method of the annotated class) only while this instance is leader;
 * elsewhere the call returns at once without doing anything. Meant for {@code void} methods such as {@code
 * @Scheduled} jobs that must run on the leader only; calling a skipped method with a return value fails.
 *
 * <p>Work that starts and stops with the leadership (e.g. a connection) listens to {@link LeaderGrantedEvent}
 * / {@link LeaderRevokedEvent} instead.
 */
@Target({ElementType.METHOD, ElementType.TYPE})
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface LeaderOnly {}
