-- Business table of the scenario 8 test service.
CREATE TABLE wallet (
    id         BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    owner      VARCHAR(64)    NOT NULL,
    balance    NUMERIC(38, 18) NOT NULL,
    api_secret VARCHAR(255)   NOT NULL,
    note       VARCHAR(255)   NOT NULL
);
