-- Orquestador de checkout (lab S22, ADR 0021). Additive: no toca V18 ni orders.
CREATE TABLE checkout_saga (
    id UUID PRIMARY KEY,
    order_id UUID NOT NULL REFERENCES orders (id),
    lines JSONB NOT NULL,
    total NUMERIC(19, 2) NOT NULL,
    currency CHAR(3) NOT NULL,
    policy JSONB NOT NULL,
    state TEXT NOT NULL,
    deadline TIMESTAMPTZ,
    retries INTEGER NOT NULL,
    reason TEXT,
    compensation_step TEXT,
    payment_requested BOOLEAN NOT NULL,
    version INTEGER NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_checkout_saga_order_id UNIQUE (order_id),
    CONSTRAINT chk_checkout_saga_lines
        CHECK (jsonb_typeof(lines) = 'array' AND jsonb_array_length(lines) > 0),
    CONSTRAINT chk_checkout_saga_total CHECK (total >= 0),
    CONSTRAINT chk_checkout_saga_currency CHECK (currency ~ '^[A-Z]{3}$'),
    CONSTRAINT chk_checkout_saga_state
        CHECK (state IN ('RESERVING_STOCK', 'CAPTURING_PAYMENT', 'COMPLETED', 'REFUNDING_PAYMENT',
                         'RELEASING_STOCK', 'COMPENSATION_STUCK', 'FAILED')),
    CONSTRAINT chk_checkout_saga_retries CHECK (retries BETWEEN 0 AND 3),
    CONSTRAINT chk_checkout_saga_reason
        CHECK (reason IS NULL
            OR reason IN ('INSUFFICIENT_STOCK', 'UNKNOWN_PRODUCT', 'PAYMENT_DECLINED',
                          'INVENTORY_TIMEOUT', 'PAYMENT_TIMEOUT')),
    CONSTRAINT chk_checkout_saga_step
        CHECK (compensation_step IS NULL
            OR compensation_step IN ('REFUND_PAYMENT', 'RELEASE_STOCK')),
    CONSTRAINT chk_checkout_saga_version CHECK (version >= 1)
);

CREATE INDEX checkout_saga_deadline ON checkout_saga (deadline) WHERE deadline IS NOT NULL;

CREATE TABLE checkout_command_outbox (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    saga_id UUID NOT NULL REFERENCES checkout_saga (id),
    event_id UUID NOT NULL UNIQUE,
    occurred_at TIMESTAMPTZ NOT NULL,
    topic TEXT NOT NULL,
    message JSONB NOT NULL,
    published_at TIMESTAMPTZ,
    CONSTRAINT chk_checkout_command_outbox_topic
        CHECK (topic IN ('inventory.checkout-commands', 'payments.checkout-commands'))
);

CREATE INDEX idx_checkout_command_outbox_pending
    ON checkout_command_outbox (saga_id, id) WHERE published_at IS NULL;
