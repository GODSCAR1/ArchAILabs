SELECT operation.id::text
FROM payments.fake_gateway_operation operation
LEFT JOIN payments.checkout_payment payment ON payment.id = operation.payment_id
WHERE payment.id IS NULL
UNION ALL
SELECT reply.id::text
FROM payments.checkout_reply_outbox reply
LEFT JOIN payments.checkout_payment payment ON payment.id = reply.saga_id
WHERE payment.id IS NULL;
