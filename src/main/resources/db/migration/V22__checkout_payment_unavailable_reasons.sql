-- Lab S25 (ADR 0023): respuesta PaymentUnavailable de Pagos. La SAGA libera stock sin devolución y
-- conserva el motivo. Expandir: no edita V19.
ALTER TABLE checkout_saga DROP CONSTRAINT chk_checkout_saga_reason;
ALTER TABLE checkout_saga ADD CONSTRAINT chk_checkout_saga_reason
    CHECK (reason IS NULL
        OR reason IN ('INSUFFICIENT_STOCK', 'UNKNOWN_PRODUCT', 'PAYMENT_DECLINED',
                      'INVENTORY_TIMEOUT', 'PAYMENT_TIMEOUT',
                      'PAYMENT_GATEWAY_UNAVAILABLE', 'PAYMENT_CAPACITY_EXCEEDED'));
