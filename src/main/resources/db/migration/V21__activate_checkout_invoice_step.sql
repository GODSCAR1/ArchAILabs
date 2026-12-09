-- Paso de factura del checkout (lab S22, ADR 0021/0022). Expandir: no edita V19 ni V20.
-- Añade el plazo de factura a las políticas persistidas, el estado ISSUING_INVOICE, un contador
-- sin tope solo en la espera reintentable y el canal de comandos de Facturación en el outbox.
UPDATE checkout_saga SET policy = policy || '{"invoiceTimeout":"PT30S"}'::jsonb;

ALTER TABLE checkout_saga DROP CONSTRAINT chk_checkout_saga_state;
ALTER TABLE checkout_saga ADD CONSTRAINT chk_checkout_saga_state
    CHECK (state IN ('RESERVING_STOCK', 'CAPTURING_PAYMENT', 'ISSUING_INVOICE', 'COMPLETED',
                     'REFUNDING_PAYMENT', 'RELEASING_STOCK', 'COMPENSATION_STUCK', 'FAILED'));

ALTER TABLE checkout_saga DROP CONSTRAINT chk_checkout_saga_retries;
ALTER TABLE checkout_saga ADD CONSTRAINT chk_checkout_saga_retries
    CHECK (retries >= 0
           AND (retries <= 3 OR state IN ('ISSUING_INVOICE', 'COMPLETED')));

ALTER TABLE checkout_command_outbox DROP CONSTRAINT chk_checkout_command_outbox_topic;
ALTER TABLE checkout_command_outbox ADD CONSTRAINT chk_checkout_command_outbox_topic
    CHECK (topic IN ('inventory.checkout-commands', 'payments.checkout-commands',
                     'billing.checkout-commands'));
