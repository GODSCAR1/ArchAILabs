SELECT id
FROM inventory_checkout_outbox o
WHERE o.message->>'sagaId' IS DISTINCT FROM o.saga_id::text
   OR o.message->>'eventId' IS DISTINCT FROM o.event_id::text
   OR o.message->>'version' IS DISTINCT FROM '1'
   OR o.message->>'occurredAt' IS NULL
   OR (o.message->>'occurredAt')::timestamptz IS DISTINCT FROM o.occurred_at
   OR o.message->>'type' NOT IN ('StockReserved', 'StockRejected', 'StockReleased')
   OR (o.message->>'type' = 'StockRejected'
       AND (o.message->'payload'->>'reason')
           NOT IN ('INSUFFICIENT_STOCK', 'UNKNOWN_PRODUCT', 'RESERVATION_CANCELLED'))
   OR (o.message->>'type' <> 'StockRejected'
       AND o.message->'payload' <> '{}'::jsonb);
