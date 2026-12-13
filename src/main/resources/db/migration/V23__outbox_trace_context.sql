-- Lab S26: contexto W3C traceparent de cada mensaje durable (metadato de transporte). Aditivo y
-- nullable: una escritura sin contexto sigue siendo válida y no se inventa un padre histórico.
ALTER TABLE outbox_event ADD COLUMN traceparent VARCHAR(55);
ALTER TABLE checkout_command_outbox ADD COLUMN traceparent VARCHAR(55);
ALTER TABLE inventory_stock_outbox ADD COLUMN traceparent VARCHAR(55);
ALTER TABLE inventory_checkout_outbox ADD COLUMN traceparent VARCHAR(55);
ALTER TABLE billing_checkout_outbox ADD COLUMN traceparent VARCHAR(55);
