package com.cryptotrading.events;

import java.util.concurrent.atomic.AtomicBoolean;
import org.apache.avro.util.ClassSecurityValidator;
import org.apache.avro.util.ClassSecurityValidator.ClassSecurityPredicate;

/**
 * Avro 1.12 only instantiates classes it trusts when it reads data (protection against gadget classes
 * named in a schema). The generated event classes have to be trusted explicitly, otherwise every read
 * fails with {@code SecurityException: Forbidden ... This class is not trusted}.
 *
 * <p>{@link #trust()} adds this package (and its sub-packages) to Avro's global list. common-kafka calls
 * it when a service starts; plain tests call it themselves.
 */
public final class EventClasses {

    /** Package of the event classes generated from {@code src/main/avro}. */
    public static final String PACKAGE = "com.cryptotrading.events";

    private static final AtomicBoolean TRUSTED = new AtomicBoolean();

    private EventClasses() {}

    /** Trusts the event classes, keeping whatever Avro already trusts. Safe to call more than once. */
    public static void trust() {
        if (TRUSTED.compareAndSet(false, true)) {
            ClassSecurityPredicate events = type -> type.getName().startsWith(PACKAGE + ".");
            ClassSecurityValidator.setGlobal(
                    ClassSecurityValidator.composite(ClassSecurityValidator.getGlobal(), events));
        }
    }
}
