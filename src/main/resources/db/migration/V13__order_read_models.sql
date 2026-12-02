CREATE TABLE projection_checkpoint (
    projection_name VARCHAR PRIMARY KEY,
    last_event_id BIGINT NOT NULL CHECK (last_event_id >= 0)
);

INSERT INTO projection_checkpoint (projection_name, last_event_id)
VALUES ('order-summaries', 0), ('order-details', 0);

CREATE TABLE projection_failure (
    event_id BIGINT NOT NULL,
    projection_name VARCHAR NOT NULL,
    error VARCHAR NOT NULL,
    failed_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (event_id, projection_name)
);

CREATE INDEX outbox_event_aggregate_idx ON outbox_event (aggregate_id);

-- Fecha original desconocida: occurredAt fecha la importación, placedAt permanece null.
INSERT INTO outbox_event
    (aggregate_id, aggregate_version, event_type, payload, occurred_at)
SELECT o.id, 1, 'order.imported.v1',
       jsonb_build_object(
           'type', 'order.imported.v1',
           'orderId', o.id,
           'aggregateVersion', 1,
           'occurredAt', now(),
           'status', COALESCE(
               (SELECT e.payload ->> 'fromStatus'
                FROM outbox_event e
                WHERE e.aggregate_id = o.id AND e.aggregate_version = 2
                ORDER BY e.id LIMIT 1),
               o.status),
           'customerId', o.customer_id,
           'customerName', c.name,
           'placedAt', NULL,
           'lines', COALESCE(
               (SELECT jsonb_agg(jsonb_build_object(
                    'productId', l.product_id,
                    'quantity', l.quantity,
                    'productName', NULL) ORDER BY l.product_id)
                FROM order_lines l WHERE l.order_id = o.id),
               '[]'::jsonb)),
       now()
FROM orders o
LEFT JOIN customers c ON c.id = o.customer_id
WHERE NOT EXISTS (
    SELECT 1 FROM outbox_event e
    WHERE e.aggregate_id = o.id
      AND e.event_type IN ('order.placed.v1', 'order.imported.v1')
);
