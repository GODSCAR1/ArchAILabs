ALTER TABLE stock ADD COLUMN stock_version BIGINT NOT NULL DEFAULT 1;

CREATE TABLE inventory_stock_outbox (
    product_id UUID NOT NULL,
    stock_version BIGINT NOT NULL,
    event_id UUID NOT NULL DEFAULT gen_random_uuid(),
    occurred_at TIMESTAMPTZ NOT NULL,
    message JSONB NOT NULL,
    published_at TIMESTAMPTZ,
    PRIMARY KEY (product_id, stock_version),
    CONSTRAINT uq_inventory_stock_outbox_event_id UNIQUE (event_id),
    CONSTRAINT chk_inventory_stock_outbox_version_positive CHECK (stock_version >= 1)
);

CREATE INDEX idx_inventory_stock_outbox_pending
    ON inventory_stock_outbox (product_id, stock_version) WHERE published_at IS NULL;

-- Carga inicial: un evento pendiente por cada saldo existente, incluido cero. La identidad y la
-- fecha se generan una sola vez y el mensaje las reutiliza.
WITH seeded AS (
    SELECT product_id,
           available,
           stock_version,
           gen_random_uuid() AS event_id,
           clock_timestamp() AS occurred_at
    FROM stock
)
INSERT INTO inventory_stock_outbox (product_id, stock_version, event_id, occurred_at, message)
SELECT product_id,
       stock_version,
       event_id,
       occurred_at,
       jsonb_build_object(
           'eventId', event_id::text,
           'type', 'StockLevelChanged',
           'version', 1,
           'occurredAt', to_char(occurred_at AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.MS"Z"'),
           'productId', product_id::text,
           'stockVersion', stock_version,
           'payload', jsonb_build_object('available', available))
FROM seeded;
