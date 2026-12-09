SELECT id
FROM payments.checkout_payment
WHERE (total IS NOT NULL AND (total < 0 OR total > 99999999999999999.99))
   OR (currency IS NOT NULL AND currency !~ '^[A-Z]{3}$')
   OR ((total IS NULL) <> (currency IS NULL));
