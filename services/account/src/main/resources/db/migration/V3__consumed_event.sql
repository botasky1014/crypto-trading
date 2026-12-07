-- Events of ledger.events the account has handled (P4-T06): common-kafka ConsumedEvents, copied from
-- common-mybatis db/fragments/consumed_event.sql.
CREATE TABLE consumed_event (
    consumer    VARCHAR(100) NOT NULL,
    event_id    UUID         NOT NULL,
    consumed_at TIMESTAMPTZ  NOT NULL DEFAULT now(),
    PRIMARY KEY (consumer, event_id)
);
