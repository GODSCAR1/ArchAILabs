SELECT id
FROM outbox_event
WHERE event_type = 'order.imported.v1'
  AND (aggregate_version <> 1
       OR payload -> 'aggregateVersion' IS DISTINCT FROM '1'::jsonb
       OR payload ->> 'type' IS DISTINCT FROM event_type
       OR payload ->> 'orderId' IS DISTINCT FROM aggregate_id::text
       OR (payload ->> 'occurredAt')::timestamptz IS DISTINCT FROM occurred_at
       OR payload -> 'placedAt' IS DISTINCT FROM 'null'::jsonb);
