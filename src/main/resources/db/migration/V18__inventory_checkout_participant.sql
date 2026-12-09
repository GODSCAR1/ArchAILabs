-- Participante de Inventario del checkout (lab S22, ADR 0021). Additive: no toca tablas previas y
-- deja libre la V19 del orquestador.
CREATE TABLE stock_reservation (
    saga_id UUID PRIMARY KEY,
    order_id UUID NOT NULL,
    state VARCHAR(16) NOT NULL,
    lines JSONB,
    reserve_result VARCHAR(32),
    cancelled_before_creation BOOLEAN NOT NULL,
    CONSTRAINT chk_stock_reservation_state
        CHECK (state IN ('ACTIVE', 'REJECTED', 'RELEASED')),
    CONSTRAINT chk_stock_reservation_result
        CHECK (reserve_result IS NULL
            OR reserve_result IN ('RESERVED', 'INSUFFICIENT_STOCK', 'UNKNOWN_PRODUCT',
                                  'RESERVATION_CANCELLED')),
    CONSTRAINT chk_stock_reservation_lines
        CHECK (lines IS NULL
            OR (jsonb_typeof(lines) = 'array' AND jsonb_array_length(lines) > 0)),
    CONSTRAINT chk_stock_reservation_cancelled
        CHECK (NOT cancelled_before_creation OR state = 'RELEASED'),
    CONSTRAINT chk_stock_reservation_early_cancel
        CHECK (NOT cancelled_before_creation OR reserve_result IS NULL),
    CONSTRAINT chk_stock_reservation_active
        CHECK (state <> 'ACTIVE' OR (lines IS NOT NULL AND reserve_result = 'RESERVED')),
    CONSTRAINT chk_stock_reservation_result_lines
        CHECK (reserve_result IS DISTINCT FROM 'RESERVED' OR lines IS NOT NULL),
    CONSTRAINT chk_stock_reservation_rejected
        CHECK (state <> 'REJECTED'
            OR (lines IS NOT NULL
                AND reserve_result IN ('INSUFFICIENT_STOCK', 'UNKNOWN_PRODUCT'))),
    CONSTRAINT chk_stock_reservation_released
        CHECK (state <> 'RELEASED' OR cancelled_before_creation OR reserve_result IS NOT NULL)
);

CREATE TABLE inventory_checkout_outbox (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    saga_id UUID NOT NULL,
    event_id UUID NOT NULL,
    occurred_at TIMESTAMPTZ NOT NULL,
    message JSONB NOT NULL,
    published_at TIMESTAMPTZ,
    CONSTRAINT uq_inventory_checkout_outbox_event_id UNIQUE (event_id)
);

CREATE INDEX idx_inventory_checkout_outbox_pending
    ON inventory_checkout_outbox (saga_id, id) WHERE published_at IS NULL;
