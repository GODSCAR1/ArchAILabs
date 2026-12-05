-- Lab S22: participante de Pagos del checkout (ADR 0021). Solo esquema payments; aditiva sobre V1.
CREATE TABLE payments.checkout_payment (
    id UUID PRIMARY KEY,
    order_id UUID NOT NULL,
    total NUMERIC(19, 2),
    currency VARCHAR(3),
    status VARCHAR(32) NOT NULL,
    charged BOOLEAN NOT NULL,
    cancelled_before_capture BOOLEAN NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT ck_checkout_payment_status CHECK (
        status IN ('PENDING', 'CAPTURED', 'DECLINED', 'CAPTURE_UNCERTAIN', 'REFUNDED')
    ),
    CONSTRAINT ck_checkout_payment_amount_pair CHECK (
        (total IS NULL AND currency IS NULL)
        OR (total IS NOT NULL AND currency IS NOT NULL)
    ),
    CONSTRAINT ck_checkout_payment_total_range CHECK (
        total IS NULL OR (total >= 0 AND total <= 99999999999999999.99)
    ),
    CONSTRAINT ck_checkout_payment_currency CHECK (
        currency IS NULL OR currency ~ '^[A-Z]{3}$'
    )
);

CREATE TABLE payments.fake_gateway_operation (
    id UUID PRIMARY KEY,
    payment_id UUID NOT NULL REFERENCES payments.checkout_payment (id),
    idempotency_key VARCHAR(255) NOT NULL,
    operation VARCHAR(16) NOT NULL,
    amount NUMERIC(19, 2) NOT NULL,
    currency VARCHAR(3) NOT NULL,
    occurred_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT uk_fake_gateway_operation_key UNIQUE (idempotency_key),
    CONSTRAINT uk_fake_gateway_operation_payment_operation UNIQUE (payment_id, operation),
    CONSTRAINT ck_fake_gateway_operation_type CHECK (operation IN ('CAPTURE', 'REFUND')),
    CONSTRAINT ck_fake_gateway_operation_amount CHECK (
        amount >= 0 AND amount <= 99999999999999999.99
    ),
    CONSTRAINT ck_fake_gateway_operation_currency CHECK (currency ~ '^[A-Z]{3}$')
);

CREATE TABLE payments.checkout_reply_outbox (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    event_id UUID NOT NULL UNIQUE,
    saga_id UUID NOT NULL,
    occurred_at TIMESTAMPTZ NOT NULL,
    message JSONB NOT NULL,
    published_at TIMESTAMPTZ
);

CREATE INDEX idx_checkout_reply_outbox_pending
    ON payments.checkout_reply_outbox (saga_id, id)
    WHERE published_at IS NULL;
