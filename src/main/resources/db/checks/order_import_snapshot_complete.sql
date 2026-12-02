SELECT o.id
FROM orders o
WHERE NOT EXISTS (
    SELECT 1 FROM outbox_event e
    WHERE e.aggregate_id = o.id
      AND e.event_type IN ('order.placed.v1', 'order.imported.v1')
);
