SELECT payment_id, operation
FROM payments.fake_gateway_operation
GROUP BY payment_id, operation
HAVING count(*) > 1;
