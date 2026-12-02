ALTER TABLE orders ADD COLUMN version INT NOT NULL DEFAULT 1;

CREATE TABLE outbox_event (
    id BIGSERIAL PRIMARY KEY,
    aggregate_id UUID NOT NULL,
    aggregate_version INT NOT NULL,
    event_type VARCHAR NOT NULL,
    payload JSONB NOT NULL,
    occurred_at TIMESTAMPTZ NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
