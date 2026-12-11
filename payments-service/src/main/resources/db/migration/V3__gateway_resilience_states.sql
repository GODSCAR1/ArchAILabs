-- Lab S25 (ADR 0023): la llamada a la pasarela sale de la transacción. Expandir: no edita V2.
-- CAPTURING / REFUNDING: el pago quedó fijado en la transacción 1 y la llamada está en curso (un reenvío
-- del comando la retoma con la misma Idempotency-Key). UNAVAILABLE: no se llamó a la pasarela (circuito
-- abierto o límite de concurrencia lleno): seguro que no se cobró; reason dice cuál de los dos.
ALTER TABLE payments.checkout_payment DROP CONSTRAINT ck_checkout_payment_status;
ALTER TABLE payments.checkout_payment ADD CONSTRAINT ck_checkout_payment_status CHECK (
    status IN ('PENDING', 'CAPTURING', 'CAPTURED', 'DECLINED', 'CAPTURE_UNCERTAIN', 'UNAVAILABLE',
               'REFUNDING', 'REFUNDED')
);

ALTER TABLE payments.checkout_payment ADD COLUMN reason VARCHAR(32);
ALTER TABLE payments.checkout_payment ADD CONSTRAINT ck_checkout_payment_reason CHECK (
    reason IS NULL OR reason IN ('PAYMENT_GATEWAY_UNAVAILABLE', 'PAYMENT_CAPACITY_EXCEEDED')
);
-- El motivo existe si y solo si el pago quedó UNAVAILABLE.
ALTER TABLE payments.checkout_payment ADD CONSTRAINT ck_checkout_payment_reason_status CHECK (
    (status = 'UNAVAILABLE') = (reason IS NOT NULL)
);
