SELECT o.product_id
FROM inventory_stock_outbox o
WHERE o.message->>'productId' <> o.product_id::text
   OR (o.message->>'stockVersion')::bigint <> o.stock_version
   OR o.message->>'eventId' <> o.event_id::text
   OR o.message->>'type' <> 'StockLevelChanged'
   OR (o.message->>'version')::int <> 1
   OR (o.message->'payload'->>'available')::int < 0
   OR EXISTS (
       SELECT 1
       FROM stock s
       WHERE s.product_id = o.product_id
         AND s.stock_version = o.stock_version
         AND s.available <> (o.message->'payload'->>'available')::int);
