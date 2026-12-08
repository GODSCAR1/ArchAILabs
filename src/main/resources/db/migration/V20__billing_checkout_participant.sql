-- Participante de Facturación del checkout (lab S22, ADR 0022). Additive: solo crea tablas
-- propias. No referencia orders, checkout_saga, stock ni pagos, y no toca la V19.
CREATE TABLE billing_invoice (
    invoice_id UUID PRIMARY KEY,
    saga_id UUID NOT NULL,
    order_id UUID NOT NULL,
    total NUMERIC(19,2) NOT NULL,
    currency CHAR(3) NOT NULL,
    issued_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT uq_billing_invoice_saga UNIQUE (saga_id),
    CONSTRAINT chk_billing_invoice_total CHECK (total >= 0),
    CONSTRAINT chk_billing_invoice_currency CHECK (currency ~ '^[A-Z]{3}$')
);

CREATE TABLE billing_checkout_outbox (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    saga_id UUID NOT NULL,
    event_id UUID NOT NULL,
    occurred_at TIMESTAMPTZ NOT NULL,
    message JSONB NOT NULL,
    published_at TIMESTAMPTZ,
    CONSTRAINT uq_billing_checkout_outbox_event_id UNIQUE (event_id)
);

CREATE INDEX idx_billing_checkout_outbox_pending
    ON billing_checkout_outbox (saga_id, id) WHERE published_at IS NULL;
