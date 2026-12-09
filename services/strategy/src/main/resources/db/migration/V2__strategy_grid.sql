-- P7-T08: jobs with ShedLock (the cancel of open orders of paused instances).
CREATE TABLE shedlock (
    name       VARCHAR(64)  PRIMARY KEY,
    lock_until TIMESTAMPTZ  NOT NULL,
    locked_at  TIMESTAMPTZ  NOT NULL,
    locked_by  VARCHAR(255) NOT NULL
);

-- Signals whose order may still be open (the cancel job, the grid's status checks).
CREATE INDEX signal_open_order_idx ON signal (instance_id)
    WHERE order_id IS NOT NULL
      AND order_status NOT IN ('FILLED', 'CANCELED', 'EXPIRED', 'REJECTED', 'REJECTED_LOCAL', 'SKIPPED', 'INVALID');
