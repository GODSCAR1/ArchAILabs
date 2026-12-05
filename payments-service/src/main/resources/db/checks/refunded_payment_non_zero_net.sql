SELECT payment.id
FROM payments.checkout_payment payment
LEFT JOIN payments.fake_gateway_operation operation ON operation.payment_id = payment.id
WHERE payment.status = 'REFUNDED'
GROUP BY payment.id
HAVING coalesce(sum(CASE operation.operation WHEN 'CAPTURE' THEN operation.amount END), 0)
     - coalesce(sum(CASE operation.operation WHEN 'REFUND' THEN operation.amount END), 0) <> 0;
