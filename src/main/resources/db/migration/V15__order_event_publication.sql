ALTER TABLE outbox_event ADD COLUMN event_id UUID NOT NULL DEFAULT gen_random_uuid();
ALTER TABLE outbox_event ADD COLUMN message JSONB;
ALTER TABLE outbox_event ADD COLUMN published_at TIMESTAMPTZ;

UPDATE outbox_event SET published_at = now();
