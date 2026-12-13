-- Lab S26: contexto W3C traceparent de cada respuesta durable (metadato de transporte). Aditivo y
-- nullable: una escritura sin contexto sigue siendo válida y no se inventa un padre histórico.
ALTER TABLE payments.checkout_reply_outbox ADD COLUMN traceparent VARCHAR(55);
