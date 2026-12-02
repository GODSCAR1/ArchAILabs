SELECT id FROM outbox_event
WHERE aggregate_version < 1
   OR payload->>'orderId' IS DISTINCT FROM aggregate_id::text
   OR payload->>'aggregateVersion' IS DISTINCT FROM aggregate_version::text
   OR payload->>'type' IS DISTINCT FROM event_type
   OR payload->>'occurredAt' IS NULL;
