-- Same as src/main/resources/db/fragments/consumed_event.sql (what a service copies into its migration).
-- consumed_event: events a Kafka consumer has handled (design.md 5.3.3, 6.1).
-- Copy into the Flyway migration of every service that consumes Kafka idempotently; the mark is
-- inserted in the business transaction by common-kafka ConsumedEvents (INSERT ... ON CONFLICT DO NOTHING).
CREATE TABLE consumed_event (
    consumer    VARCHAR(100) NOT NULL,
    event_id    UUID         NOT NULL,
    consumed_at TIMESTAMPTZ  NOT NULL DEFAULT now(),
    PRIMARY KEY (consumer, event_id)
);
