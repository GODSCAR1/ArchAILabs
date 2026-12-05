-- Contraer del lab S24 (expandir-contraer, ADR 0018 y ADR 0020).
-- Desde el lab S24 ninguna versión de ordering-service lee ni escribe estas tablas:
--   projection_checkpoint, projection_failure: las proyecciones de CQRS consumen ordering.order-events
--     con un grupo de Kafka cada una (paso 9) y los rechazos van al DLT.
--   order_confirmation_outbox: el stock se publica por inventory.stock-levels (paso 6) y se retiró el
--     relay HTTP hacia catalog-service.
DROP TABLE projection_failure;
DROP TABLE projection_checkpoint;
DROP TABLE order_confirmation_outbox;
