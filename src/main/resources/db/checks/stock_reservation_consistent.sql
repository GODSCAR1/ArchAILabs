SELECT saga_id
FROM stock_reservation
WHERE (state = 'ACTIVE' AND (lines IS NULL OR reserve_result IS DISTINCT FROM 'RESERVED'))
   OR (state = 'REJECTED'
       AND (lines IS NULL
            OR reserve_result NOT IN ('INSUFFICIENT_STOCK', 'UNKNOWN_PRODUCT')))
   OR (state = 'RELEASED' AND NOT cancelled_before_creation AND reserve_result IS NULL)
   OR (cancelled_before_creation AND reserve_result IS NOT NULL)
   OR (reserve_result = 'RESERVED' AND lines IS NULL)
   OR EXISTS (
       SELECT 1
       FROM jsonb_array_elements(COALESCE(lines, '[]'::jsonb)) line
       WHERE jsonb_typeof(line) <> 'object'
          OR (line->>'productId') IS NULL
          OR (line->>'quantity') IS NULL
          OR (line->>'quantity') !~ '^[0-9]+$'
          OR (line->>'quantity')::bigint < 1)
   OR jsonb_array_length(COALESCE(lines, '[]'::jsonb)) <> (
       SELECT count(DISTINCT line->>'productId')
       FROM jsonb_array_elements(COALESCE(lines, '[]'::jsonb)) line);
